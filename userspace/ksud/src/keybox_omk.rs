//! Derive the EC-only OMK copy of a single-box keybox.
//!
//! The engine carrier (`ta-enhanced`) and the engine (`Oh My Keymint`) read two
//! different copies of the same keybox:
//!
//!   * carrier live: `/data/adb/tricky_store/keybox.xml` (EC+RSA, PKCS#8);
//!   * engine copy: `/data/misc/keystore/omk/keybox.xml`, mirrored from
//!     `/data/adb/tricky_store/keybox-omk.xml`.
//!
//! OMK 1.3.0 only imports SEC1 EC private keys with `[0] named-curve parameters`
//! and its RSA parser rejects the PKCS#8 RSA entry bundled in the carrier pool,
//! so the engine copy has to be **derived**: strip every RSA `<Key>`, convert the
//! EC private key to SEC1 (PKCS#8 inner key or missing `[0]` parameters, with the
//! curve OID taken from the leaf certificate SPKI), and keep the rest of the
//! document byte-for-byte.
//!
//! Keeping the rest verbatim is deliberate: the manager's `ecOnlySec1Xml()`
//! rewrites only the private-key PEM content and drops RSA blocks, and the live
//! copy is written from its `ecOnly` output. If we re-serialised the XML here,
//! the derived bytes would differ from the manager-written OMK/target even
//! though the key material is identical, and the consistency check could never
//! pass for manager-applied boxes. Whitespace-preserving edits make:
//!
//!   * a single-box EC+RSA source derive to the same bytes whether it is still
//!     the bundled pool or the manager's RSA-stripped live copy;
//!   * an already EC-only SEC1-with-parameters document (e.g. the bundled
//!     `keybox-omk.xml`) derive to itself, byte-for-byte.
//!
//! Multi-box pools, non-EC-only boxes and malformed documents are rejected with
//! a fixed reason token so callers fall back to the packaged OMK copy instead
//! of installing something OMK cannot import. No error carries key material.

use std::fmt;
use std::fs::{self, File};
use std::io::Write;
use std::path::Path;

const ROOT_ELEMENT: &str = "AndroidAttestation";
const KEYBOX_ELEMENT: &str = "Keybox";
const KEY_ELEMENT: &str = "Key";
const PRIVATE_KEY_ELEMENT: &str = "PrivateKey";
const CERTIFICATE_CHAIN_ELEMENT: &str = "CertificateChain";
const CERTIFICATE_COUNT_ELEMENT: &str = "NumberOfCertificates";
const CERTIFICATE_ELEMENT: &str = "Certificate";
const KEYBOX_COUNT_ELEMENT: &str = "NumberOfKeyboxes";

/// ASN.1 OID body for `id-ecPublicKey` (1.2.840.10045.2.1).
const ID_EC_PUBLIC_KEY_OID: &[u8] = &[0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02, 0x01];
const MIN_CERTIFICATES: usize = 2;
const MAX_CERTIFICATES: usize = 8;

/// Fixed, content-free failure reasons for [`derive_omk`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OmkError {
    /// The live file is not valid UTF-8.
    InvalidUtf8,
    /// The XML root is not `<AndroidAttestation>`.
    NotAttestation,
    /// Malformed XML, unsupported constructs (DOCTYPE/CDATA-in-leaf/comments in
    /// leaf text) or an unexpected element placement.
    UnsupportedXml,
    /// The document carries no `<Keybox>`.
    NoKeybox,
    /// The document is a pool (more than one `<Keybox>`).
    MultipleKeyboxes,
    /// `<NumberOfKeyboxes>` is missing or does not declare exactly one box.
    BadKeyboxCount,
    /// An element outside the expected `Keybox`/`Key`/`PrivateKey` layout.
    UnexpectedElement,
    /// A `<Key>` has no `algorithm` attribute.
    MissingAlgorithm,
    /// A `<Key>` uses something other than `rsa` / `ec` / `ecdsa`.
    UnsupportedAlgorithm,
    /// No EC key remains after stripping RSA entries.
    NoEcKey,
    /// More than one EC key: OMK would silently keep only one of them.
    MultipleEcKeys,
    /// The EC `<Key>` has no `<PrivateKey>`.
    MissingPrivateKey,
    /// The EC `<Key>` has no `<CertificateChain>`.
    MissingCertificateChain,
    /// `<NumberOfCertificates>` is missing, duplicated, unparsable, or does not
    /// match the carried `<Certificate>` count.
    BadCertificateCount,
    /// The chain is outside the 2..=8 certificates the format accepts.
    CertificateCountOutOfRange,
    /// A `<Certificate>` is missing/invalid PEM.
    InvalidPem,
    /// PEM wraps a key type other than PKCS#8 or SEC1 EC private key.
    UnsupportedPrivateKey,
    /// ASN.1/DER is malformed for the expected structure.
    InvalidDer,
    /// Leaf certificate has no named EC curve to copy into SEC1 parameters.
    MissingCurve,
}

impl OmkError {
    /// Fixed token safe to print/log (never contains key material).
    #[must_use]
    pub const fn reason(self) -> &'static str {
        match self {
            Self::InvalidUtf8 => "invalid-utf8",
            Self::NotAttestation => "not-attestation",
            Self::UnsupportedXml => "unsupported-xml",
            Self::NoKeybox => "no-keybox",
            Self::MultipleKeyboxes => "multi-box",
            Self::BadKeyboxCount => "bad-keybox-count",
            Self::UnexpectedElement => "unexpected-element",
            Self::MissingAlgorithm => "missing-algorithm",
            Self::UnsupportedAlgorithm => "unsupported-algorithm",
            Self::NoEcKey => "no-ec-key",
            Self::MultipleEcKeys => "multiple-ec-keys",
            Self::MissingPrivateKey => "missing-private-key",
            Self::MissingCertificateChain => "missing-certificate-chain",
            Self::BadCertificateCount => "bad-certificate-count",
            Self::CertificateCountOutOfRange => "certificate-count-out-of-range",
            Self::InvalidPem => "invalid-pem",
            Self::UnsupportedPrivateKey => "unsupported-private-key",
            Self::InvalidDer => "invalid-der",
            Self::MissingCurve => "missing-curve",
        }
    }
}

impl fmt::Display for OmkError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.reason())
    }
}

impl std::error::Error for OmkError {}

/// What one `keybox omk` derivation did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DerivedOmk {
    /// Complete derived XML document (safe to write to the engine copy).
    pub xml: String,
    /// Number of RSA `<Key>` blocks removed.
    pub rsa_removed: usize,
    /// Whether the EC private key PEM was rewritten (PKCS#8 -> SEC1 or missing
    /// SEC1 `[0]` curve parameters).
    pub key_converted: bool,
    /// Final `algorithm` attribute of the single EC key (`ec` or `ecdsa`).
    pub algorithm: String,
}

/// Result of comparing a derived OMK document with the two on-disk copies.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConsistencyReport {
    /// SHA-256 of the derived OMK document.
    pub derived_sha256: String,
    /// SHA-256 of the carrier copy (`/data/adb/tricky_store/keybox-omk.xml`).
    pub carrier_sha256: String,
    /// SHA-256 of the engine copy (`/data/misc/keystore/omk/keybox.xml`).
    pub target_sha256: String,
    /// Carrier copy is byte-identical to the derived document.
    pub carrier_matches: bool,
    /// Engine copy is byte-identical to the derived document.
    pub target_matches: bool,
}

impl ConsistencyReport {
    /// Both copies match the derived document.
    #[must_use]
    pub const fn is_consistent(&self) -> bool {
        self.carrier_matches && self.target_matches
    }
}

/// Derive the engine (OMK) copy from a single-box keybox document.
///
/// # Errors
///
/// Returns a fixed [`OmkError`] for multi-box pools, non-EC boxes, missing
/// certificate chains and malformed XML/DER; never includes key material.
pub fn derive_omk_details(xml: &str) -> Result<DerivedOmk, OmkError> {
    let root = parse_tree(xml)?;
    if root.name != ROOT_ELEMENT {
        return Err(OmkError::NotAttestation);
    }

    let mut keybox_count = 0usize;
    count_named(&root, KEYBOX_ELEMENT, &mut keybox_count);
    if keybox_count == 0 {
        return Err(OmkError::NoKeybox);
    }
    if keybox_count > 1 {
        return Err(OmkError::MultipleKeyboxes);
    }
    let keybox = root
        .children
        .iter()
        .find(|child| child.name == KEYBOX_ELEMENT)
        .ok_or(OmkError::NoKeybox)?;

    let mut declared_boxes: Option<&Element> = None;
    for child in &root.children {
        match child.name.as_str() {
            KEYBOX_COUNT_ELEMENT => {
                if declared_boxes.replace(child).is_some() {
                    return Err(OmkError::BadKeyboxCount);
                }
            }
            KEYBOX_ELEMENT => {}
            _ => return Err(OmkError::UnexpectedElement),
        }
    }
    let declared_boxes = declared_boxes.ok_or(OmkError::BadKeyboxCount)?;
    if element_text(xml, declared_boxes)? != "1" {
        return Err(OmkError::BadKeyboxCount);
    }

    let mut keys: Vec<&Element> = Vec::new();
    for child in &keybox.children {
        if child.name == KEY_ELEMENT {
            keys.push(child);
        } else {
            return Err(OmkError::UnexpectedElement);
        }
    }
    if keys.is_empty() {
        return Err(OmkError::NoEcKey);
    }

    let mut edits: Vec<Edit> = Vec::new();
    let mut ec_key: Option<&Element> = None;
    let mut ec_algorithm = String::new();
    let mut rsa_removed = 0usize;
    for key in &keys {
        let algorithm = key
            .attrs
            .iter()
            .find(|attribute| attribute.name == "algorithm")
            .ok_or(OmkError::MissingAlgorithm)?;
        let normalized = algorithm.value.trim().to_ascii_lowercase();
        match normalized.as_str() {
            "rsa" => {
                rsa_removed += 1;
                edits.push(Edit {
                    start: key.start,
                    end: key.end,
                    replacement: String::new(),
                });
            }
            "ec" | "ecdsa" => {
                if ec_key.is_some() {
                    return Err(OmkError::MultipleEcKeys);
                }
                ec_key = Some(key);
                ec_algorithm.clone_from(&normalized);
                if algorithm.value != normalized {
                    edits.push(Edit {
                        start: algorithm.value_start,
                        end: algorithm.value_end,
                        replacement: normalized,
                    });
                }
            }
            _ => return Err(OmkError::UnsupportedAlgorithm),
        }
    }
    let ec_key = ec_key.ok_or(OmkError::NoEcKey)?;

    let mut private_key: Option<&Element> = None;
    let mut chain: Option<&Element> = None;
    for child in &ec_key.children {
        match child.name.as_str() {
            PRIVATE_KEY_ELEMENT => {
                if private_key.replace(child).is_some() {
                    return Err(OmkError::UnsupportedXml);
                }
            }
            CERTIFICATE_CHAIN_ELEMENT => {
                if chain.replace(child).is_some() {
                    return Err(OmkError::UnsupportedXml);
                }
            }
            _ => return Err(OmkError::UnexpectedElement),
        }
    }
    let private_key = private_key.ok_or(OmkError::MissingPrivateKey)?;
    let chain = chain.ok_or(OmkError::MissingCertificateChain)?;

    let mut certificates: Vec<&Element> = Vec::new();
    let mut declared_certs: Option<&Element> = None;
    for child in &chain.children {
        match child.name.as_str() {
            CERTIFICATE_COUNT_ELEMENT => {
                if declared_certs.replace(child).is_some() {
                    return Err(OmkError::BadCertificateCount);
                }
            }
            CERTIFICATE_ELEMENT => certificates.push(child),
            _ => return Err(OmkError::UnexpectedElement),
        }
    }
    let declared_certs = declared_certs.ok_or(OmkError::BadCertificateCount)?;
    let declared_certs: usize = element_text(xml, declared_certs)?
        .parse()
        .map_err(|_| OmkError::BadCertificateCount)?;
    if declared_certs != certificates.len() {
        return Err(OmkError::BadCertificateCount);
    }
    if !(MIN_CERTIFICATES..=MAX_CERTIFICATES).contains(&certificates.len()) {
        return Err(OmkError::CertificateCountOutOfRange);
    }

    let private_text = element_text(xml, private_key)?;
    let (label, private_der) = decode_pem(private_text)?;
    let converted = match label.as_str() {
        "PRIVATE KEY" => {
            let inner = pkcs8_inner_ec_private_key(&private_der)?;
            let cert_der = certificate_der(xml, certificates[0])?;
            Some(ensure_sec1_curve_parameters(inner, &cert_der)?)
        }
        "EC PRIVATE KEY" => {
            let layout = sec1_layout(&private_der)?;
            if layout.has_parameters(&private_der) {
                None
            } else {
                let cert_der = certificate_der(xml, certificates[0])?;
                Some(ensure_sec1_curve_parameters(&private_der, &cert_der)?)
            }
        }
        _ => return Err(OmkError::UnsupportedPrivateKey),
    };
    let key_converted = converted.is_some();
    if let Some(sec1) = converted {
        let wrapped = encode_ec_private_key_pem(&sec1);
        edits.push(Edit {
            start: private_key.content_start,
            end: private_key.content_end,
            replacement: format!("\n{wrapped}\n"),
        });
    }

    let output = apply_edits(xml, edits)?;
    Ok(DerivedOmk {
        xml: output,
        rsa_removed,
        key_converted,
        algorithm: ec_algorithm,
    })
}

/// Derive the engine (OMK) copy from a single-box keybox document.
///
/// # Errors
///
/// Returns a fixed [`OmkError`] for multi-box pools, non-EC boxes, missing
/// certificate chains and malformed XML/DER; never includes key material.
pub fn derive_omk(xml: &str) -> Result<String, OmkError> {
    derive_omk_details(xml).map(|derived| derived.xml)
}

/// Compare the two on-disk OMK copies against the OMK derived from the live
/// keybox bytes. Byte comparison is exact (the shell and manager derive the
/// same document with the same whitespace-preserving transform).
///
/// # Errors
///
/// Returns a fixed [`OmkError`] when `live` is not derivable (multi-box, no EC
/// key, invalid UTF-8/XML/DER).
pub fn consistency(
    live: &[u8],
    carrier: &[u8],
    target: &[u8],
) -> Result<ConsistencyReport, OmkError> {
    let live_text = std::str::from_utf8(live).map_err(|_| OmkError::InvalidUtf8)?;
    let derived = derive_omk(live_text)?;
    let derived_bytes = derived.as_bytes();
    Ok(ConsistencyReport {
        derived_sha256: sha256::digest(derived_bytes),
        carrier_sha256: sha256::digest(carrier),
        target_sha256: sha256::digest(target),
        carrier_matches: carrier == derived_bytes,
        target_matches: target == derived_bytes,
    })
}

/// Atomically write `contents` to `destination` with mode `0644` (on Unix).
///
/// A hidden temp file in the destination directory is synced and renamed over
/// the destination, so neither a crash nor a concurrent reader sees a partial
/// XML document.
///
/// # Errors
///
/// Returns the OS error when creating the temp file, writing, syncing,
/// chmod'ing or renaming fails. On Windows, where rename cannot replace an
/// existing file, the destination is removed first and the failure is reported.
pub fn write_atomic(destination: &Path, contents: &[u8]) -> std::io::Result<()> {
    let parent = destination.parent().ok_or_else(|| {
        std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "destination has no parent directory",
        )
    })?;
    fs::create_dir_all(parent)?;
    let file_name = destination.file_name().ok_or_else(|| {
        std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "destination has no file name",
        )
    })?;
    let mut temp_name = std::ffi::OsString::from(".");
    temp_name.push(file_name);
    temp_name.push(".xudc.tmp");
    let temp = parent.join(temp_name);
    {
        let mut file = File::create(&temp)?;
        file.write_all(contents)?;
        file.sync_all()?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            file.set_permissions(fs::Permissions::from_mode(0o644))?;
        }
    }
    match fs::rename(&temp, destination) {
        Ok(()) => Ok(()),
        Err(error) => {
            #[cfg(windows)]
            {
                if destination.is_file() {
                    fs::remove_file(destination)?;
                    let retry = fs::rename(&temp, destination);
                    if retry.is_err() {
                        let _ = fs::remove_file(&temp);
                    }
                    return retry;
                }
            }
            let _ = fs::remove_file(&temp);
            Err(error)
        }
    }
}

// ---------------------------------------------------------------------------
// Whitespace-preserving edits
// ---------------------------------------------------------------------------

struct Edit {
    start: usize,
    end: usize,
    replacement: String,
}

fn apply_edits(xml: &str, mut edits: Vec<Edit>) -> Result<String, OmkError> {
    edits.sort_by_key(|edit| edit.start);
    let mut output = String::with_capacity(xml.len());
    let mut cursor = 0usize;
    for edit in edits {
        if edit.start < cursor || edit.end < edit.start || edit.end > xml.len() {
            return Err(OmkError::UnsupportedXml);
        }
        output.push_str(
            xml.get(cursor..edit.start)
                .ok_or(OmkError::UnsupportedXml)?,
        );
        output.push_str(&edit.replacement);
        cursor = edit.end;
    }
    output.push_str(xml.get(cursor..).ok_or(OmkError::UnsupportedXml)?);
    Ok(output)
}

// ---------------------------------------------------------------------------
// Minimal XML element tree (position-preserving)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
struct Attribute {
    name: String,
    value: String,
    value_start: usize,
    value_end: usize,
}

#[derive(Debug, Clone)]
struct Element {
    name: String,
    start: usize,
    content_start: usize,
    content_end: usize,
    end: usize,
    attrs: Vec<Attribute>,
    children: Vec<Self>,
}

struct ParsedTag {
    name: String,
    closing: bool,
    self_closing: bool,
    end: usize,
    attrs: Vec<Attribute>,
}

fn parse_tree(xml: &str) -> Result<Element, OmkError> {
    let bytes = xml.as_bytes();
    let mut pos = 0usize;
    let mut stack: Vec<Element> = Vec::new();
    let mut root: Option<Element> = None;
    while pos < bytes.len() {
        if bytes[pos] != b'<' {
            let next = xml[pos..]
                .find('<')
                .map_or(bytes.len(), |offset| pos + offset);
            let text = xml.get(pos..next).ok_or(OmkError::UnsupportedXml)?;
            if stack.is_empty() && !text.trim().is_empty() {
                return Err(OmkError::UnsupportedXml);
            }
            pos = next;
            continue;
        }
        let rest = xml.get(pos..).ok_or(OmkError::UnsupportedXml)?;
        if rest.starts_with("<?") {
            let end = rest.find("?>").ok_or(OmkError::UnsupportedXml)?;
            pos += end + 2;
            continue;
        }
        if rest.starts_with("<!--") {
            let end = rest.find("-->").ok_or(OmkError::UnsupportedXml)?;
            pos += end + 3;
            continue;
        }
        // CDATA inside leaf text is rejected by `element_text` (it sees '<'),
        // but a CDATA section between elements can be skipped like comments.
        if rest.starts_with("<![CDATA[") {
            let end = rest.find("]]>").ok_or(OmkError::UnsupportedXml)?;
            pos += end + 3;
            continue;
        }
        if rest.starts_with("<!") {
            return Err(OmkError::UnsupportedXml);
        }
        let tag = parse_tag(xml, pos)?;
        if tag.closing {
            let mut element = stack.pop().ok_or(OmkError::UnsupportedXml)?;
            if element.name != tag.name {
                return Err(OmkError::UnsupportedXml);
            }
            element.content_end = pos;
            element.end = tag.end;
            if let Some(parent) = stack.last_mut() {
                parent.children.push(element);
            } else if root.is_none() {
                root = Some(element);
            } else {
                return Err(OmkError::UnsupportedXml);
            }
        } else {
            let element = Element {
                name: tag.name,
                start: pos,
                content_start: tag.end,
                content_end: if tag.self_closing { tag.end } else { 0 },
                end: if tag.self_closing { tag.end } else { 0 },
                attrs: tag.attrs,
                children: Vec::new(),
            };
            if tag.self_closing {
                if let Some(parent) = stack.last_mut() {
                    parent.children.push(element);
                } else if root.is_none() {
                    root = Some(element);
                } else {
                    return Err(OmkError::UnsupportedXml);
                }
            } else {
                stack.push(element);
            }
        }
        pos = tag.end;
    }
    if !stack.is_empty() {
        return Err(OmkError::UnsupportedXml);
    }
    root.ok_or(OmkError::UnsupportedXml)
}

fn parse_tag(xml: &str, at: usize) -> Result<ParsedTag, OmkError> {
    let bytes = xml.as_bytes();
    let mut index = at + 1;
    let closing = bytes.get(index) == Some(&b'/');
    if closing {
        index += 1;
    }
    let name_start = index;
    while let Some(&byte) = bytes.get(index) {
        if matches!(byte, b' ' | b'\t' | b'\r' | b'\n' | b'/' | b'>') {
            break;
        }
        index += 1;
    }
    let name = xml.get(name_start..index).ok_or(OmkError::UnsupportedXml)?;
    validate_name(name)?;
    if closing {
        while matches!(bytes.get(index), Some(b' ' | b'\t' | b'\r' | b'\n')) {
            index += 1;
        }
        if bytes.get(index) != Some(&b'>') {
            return Err(OmkError::UnsupportedXml);
        }
        return Ok(ParsedTag {
            name: name.to_string(),
            closing: true,
            self_closing: false,
            end: index + 1,
            attrs: Vec::new(),
        });
    }

    let mut attrs: Vec<Attribute> = Vec::new();
    loop {
        while matches!(bytes.get(index), Some(b' ' | b'\t' | b'\r' | b'\n')) {
            index += 1;
        }
        match bytes.get(index) {
            Some(b'>') => {
                return Ok(ParsedTag {
                    name: name.to_string(),
                    closing: false,
                    self_closing: false,
                    end: index + 1,
                    attrs,
                });
            }
            Some(b'/') => {
                if bytes.get(index + 1) == Some(&b'>') {
                    return Ok(ParsedTag {
                        name: name.to_string(),
                        closing: false,
                        self_closing: true,
                        end: index + 2,
                        attrs,
                    });
                }
                return Err(OmkError::UnsupportedXml);
            }
            Some(_) => {
                let attribute_start = index;
                while let Some(&byte) = bytes.get(index) {
                    if matches!(byte, b' ' | b'\t' | b'\r' | b'\n' | b'=' | b'/' | b'>') {
                        break;
                    }
                    index += 1;
                }
                let attribute_name = xml
                    .get(attribute_start..index)
                    .ok_or(OmkError::UnsupportedXml)?;
                validate_name(attribute_name)?;
                while matches!(bytes.get(index), Some(b' ' | b'\t' | b'\r' | b'\n')) {
                    index += 1;
                }
                if bytes.get(index) != Some(&b'=') {
                    return Err(OmkError::UnsupportedXml);
                }
                index += 1;
                while matches!(bytes.get(index), Some(b' ' | b'\t' | b'\r' | b'\n')) {
                    index += 1;
                }
                let quote = *bytes.get(index).ok_or(OmkError::UnsupportedXml)?;
                if quote != b'"' && quote != b'\'' {
                    return Err(OmkError::UnsupportedXml);
                }
                index += 1;
                let value_start = index;
                while let Some(&byte) = bytes.get(index) {
                    if byte == quote {
                        break;
                    }
                    if byte == b'<' || byte < 0x20 {
                        return Err(OmkError::UnsupportedXml);
                    }
                    index += 1;
                }
                if bytes.get(index) != Some(&quote) {
                    return Err(OmkError::UnsupportedXml);
                }
                let value_end = index;
                let value = xml
                    .get(value_start..value_end)
                    .ok_or(OmkError::UnsupportedXml)?;
                if attrs.iter().any(|existing| existing.name == attribute_name) {
                    return Err(OmkError::UnsupportedXml);
                }
                attrs.push(Attribute {
                    name: attribute_name.to_string(),
                    value: value.to_string(),
                    value_start,
                    value_end,
                });
                index += 1;
            }
            None => return Err(OmkError::UnsupportedXml),
        }
    }
}

fn validate_name(name: &str) -> Result<(), OmkError> {
    let mut chars = name.chars();
    let Some(first) = chars.next() else {
        return Err(OmkError::UnsupportedXml);
    };
    if !(first.is_ascii_alphabetic() || first == '_') {
        return Err(OmkError::UnsupportedXml);
    }
    if chars.all(|ch| ch.is_ascii_alphanumeric() || matches!(ch, '_' | '-' | '.' | ':')) {
        Ok(())
    } else {
        Err(OmkError::UnsupportedXml)
    }
}

fn element_text<'a>(xml: &'a str, element: &Element) -> Result<&'a str, OmkError> {
    if element.content_end < element.content_start {
        return Err(OmkError::UnsupportedXml);
    }
    let raw = xml
        .get(element.content_start..element.content_end)
        .ok_or(OmkError::UnsupportedXml)?;
    if raw.contains('<') {
        return Err(OmkError::UnsupportedXml);
    }
    Ok(raw.trim())
}

fn count_named(element: &Element, name: &str, count: &mut usize) {
    if element.name == name {
        *count += 1;
    }
    for child in &element.children {
        count_named(child, name, count);
    }
}

// ---------------------------------------------------------------------------
// PEM / base64
// ---------------------------------------------------------------------------

/// Decode exactly one PEM block; returns its label and DER bytes.
fn decode_pem(text: &str) -> Result<(String, Vec<u8>), OmkError> {
    let mut blocks: Vec<(String, String)> = Vec::new();
    let mut current: Option<(String, String)> = None;
    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        if let Some(label) = pem_delimiter(line, "-----BEGIN ") {
            if current.is_some()
                || !blocks.is_empty()
                || label.is_empty()
                || label.contains("-----")
            {
                return Err(OmkError::InvalidPem);
            }
            current = Some((label.to_string(), String::new()));
        } else if let Some(label) = pem_delimiter(line, "-----END ") {
            let Some((open_label, body)) = current.take() else {
                return Err(OmkError::InvalidPem);
            };
            if label != open_label {
                return Err(OmkError::InvalidPem);
            }
            blocks.push((open_label, body));
        } else {
            let Some((_, body)) = current.as_mut() else {
                return Err(OmkError::InvalidPem);
            };
            if line.contains("-----") || line.contains('<') || line.contains('>') {
                return Err(OmkError::InvalidPem);
            }
            body.push_str(line);
        }
    }
    if current.is_some() || blocks.len() != 1 {
        return Err(OmkError::InvalidPem);
    }
    let (label, body) = blocks.pop().ok_or(OmkError::InvalidPem)?;
    let der = base64_decode(&body).ok_or(OmkError::InvalidPem)?;
    if der.is_empty() {
        return Err(OmkError::InvalidPem);
    }
    Ok((label, der))
}

fn pem_delimiter<'a>(line: &'a str, prefix: &str) -> Option<&'a str> {
    let rest = line.strip_prefix(prefix)?;
    rest.strip_suffix("-----")
}

fn base64_decode(text: &str) -> Option<Vec<u8>> {
    let symbols: Vec<u8> = text
        .bytes()
        .filter(|byte| !byte.is_ascii_whitespace())
        .collect();
    if symbols.is_empty() || !symbols.len().is_multiple_of(4) {
        return None;
    }
    let groups = symbols.as_chunks::<4>().0;
    let mut output = Vec::with_capacity(groups.len() * 3);
    for (group_index, chunk) in groups.iter().enumerate() {
        let last = group_index + 1 == groups.len();
        let mut values = [0u8; 4];
        let mut pad = 0usize;
        for (slot, &byte) in chunk.iter().enumerate() {
            if byte == b'=' {
                if !last || slot < 2 {
                    return None;
                }
                pad += 1;
                values[slot] = 0;
            } else {
                if pad > 0 {
                    return None;
                }
                values[slot] = match byte {
                    b'A'..=b'Z' => byte - b'A',
                    b'a'..=b'z' => byte - b'a' + 26,
                    b'0'..=b'9' => byte - b'0' + 52,
                    b'+' => 62,
                    b'/' => 63,
                    _ => return None,
                };
            }
        }
        if pad == 2 && values[1] & 0x0F != 0 {
            return None;
        }
        if pad == 1 && values[2] & 0x03 != 0 {
            return None;
        }
        output.push((values[0] << 2) | (values[1] >> 4));
        if pad < 2 {
            output.push(((values[1] & 0x0F) << 4) | (values[2] >> 2));
        }
        if pad < 1 {
            output.push(((values[2] & 0x03) << 6) | values[3]);
        }
    }
    Some(output)
}

fn base64_encode(data: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut output = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let first = chunk[0];
        let second = chunk.get(1).copied().unwrap_or(0);
        let third = chunk.get(2).copied().unwrap_or(0);
        output.push(char::from(TABLE[usize::from(first >> 2)]));
        output.push(char::from(
            TABLE[usize::from(((first & 0x03) << 4) | (second >> 4))],
        ));
        if chunk.len() > 1 {
            output.push(char::from(
                TABLE[usize::from(((second & 0x0F) << 2) | (third >> 6))],
            ));
        } else {
            output.push('=');
        }
        if chunk.len() > 2 {
            output.push(char::from(TABLE[usize::from(third & 0x3F)]));
        } else {
            output.push('=');
        }
    }
    output
}

fn encode_ec_private_key_pem(der: &[u8]) -> String {
    let encoded = base64_encode(der);
    let mut output = String::from("-----BEGIN EC PRIVATE KEY-----\n");
    for (index, byte) in encoded.bytes().enumerate() {
        if index > 0 && index % 64 == 0 {
            output.push('\n');
        }
        output.push(char::from(byte));
    }
    output.push_str("\n-----END EC PRIVATE KEY-----");
    output
}

// ---------------------------------------------------------------------------
// DER
// ---------------------------------------------------------------------------

/// Read one strict DER TLV, returning `(tag, content_start, content_end, next)`.
fn read_tlv(data: &[u8], offset: usize) -> Result<(u8, usize, usize, usize), OmkError> {
    let tag = *data.get(offset).ok_or(OmkError::InvalidDer)?;
    let first_length = *data.get(offset + 1).ok_or(OmkError::InvalidDer)?;
    let (length, body_start) = if first_length & 0x80 == 0 {
        (usize::from(first_length), offset + 2)
    } else {
        let count = usize::from(first_length & 0x7F);
        if count == 0 || count > 4 {
            return Err(OmkError::InvalidDer);
        }
        let mut length = 0usize;
        for index in 0..count {
            let byte = *data.get(offset + 2 + index).ok_or(OmkError::InvalidDer)?;
            length = (length << 8) | usize::from(byte);
        }
        (length, offset + 2 + count)
    };
    let body_end = body_start.checked_add(length).ok_or(OmkError::InvalidDer)?;
    if body_end > data.len() {
        return Err(OmkError::InvalidDer);
    }
    Ok((tag, body_start, body_end, body_end))
}

/// Read one TLV at `offset` and return `(tag, content, next_offset)`.
fn tlv_at(data: &[u8], offset: usize) -> Result<(u8, &[u8], usize), OmkError> {
    let (tag, start, end, next) = read_tlv(data, offset)?;
    let body = data.get(start..end).ok_or(OmkError::InvalidDer)?;
    Ok((tag, body, next))
}

fn der_tlv(tag: u8, body: &[u8]) -> Vec<u8> {
    let mut output = Vec::with_capacity(body.len() + 6);
    output.push(tag);
    let length = body.len();
    if length < 0x80 {
        output.push(length as u8);
    } else {
        let bytes = length.to_be_bytes();
        let first = bytes
            .iter()
            .position(|&byte| byte != 0)
            .unwrap_or(bytes.len() - 1);
        output.push(0x80 | (bytes.len() - first) as u8);
        output.extend_from_slice(&bytes[first..]);
    }
    output.extend_from_slice(body);
    output
}

fn pkcs8_inner_ec_private_key(der: &[u8]) -> Result<&[u8], OmkError> {
    let (tag, body, next) = tlv_at(der, 0)?;
    if tag != 0x30 || next != der.len() {
        return Err(OmkError::InvalidDer);
    }
    let (version_tag, _, after_version) = tlv_at(body, 0)?;
    if version_tag != 0x02 {
        return Err(OmkError::InvalidDer);
    }
    let (algorithm_tag, algorithm, after_algorithm) = tlv_at(body, after_version)?;
    if algorithm_tag != 0x30 {
        return Err(OmkError::InvalidDer);
    }
    let (oid_tag, oid, _) = tlv_at(algorithm, 0)?;
    if oid_tag != 0x06 || oid != ID_EC_PUBLIC_KEY_OID {
        return Err(OmkError::UnsupportedPrivateKey);
    }
    let (key_tag, key, _) = tlv_at(body, after_algorithm)?;
    if key_tag != 0x04 {
        return Err(OmkError::InvalidDer);
    }
    Ok(key)
}

struct Sec1Layout {
    body_start: usize,
    body_end: usize,
    after_private_key: usize,
}

impl Sec1Layout {
    fn has_parameters(&self, sec1: &[u8]) -> bool {
        self.after_private_key < self.body_end && sec1.get(self.after_private_key) == Some(&0xA0)
    }
}

fn sec1_layout(der: &[u8]) -> Result<Sec1Layout, OmkError> {
    let (tag, body_start, body_end, next) = read_tlv(der, 0)?;
    if tag != 0x30 || next != der.len() {
        return Err(OmkError::InvalidDer);
    }
    let (version_tag, _, _, after_version) = read_tlv(der, body_start)?;
    if version_tag != 0x02 {
        return Err(OmkError::InvalidDer);
    }
    let (key_tag, _, key_end, after_private_key) = read_tlv(der, after_version)?;
    if key_tag != 0x04 || key_end > body_end {
        return Err(OmkError::InvalidDer);
    }
    let mut cursor = after_private_key;
    while cursor < body_end {
        let (_, start, end, next) = read_tlv(der, cursor)?;
        if end > body_end || end <= start || next <= cursor {
            return Err(OmkError::InvalidDer);
        }
        cursor = next;
    }
    Ok(Sec1Layout {
        body_start,
        body_end,
        after_private_key,
    })
}

fn ensure_sec1_curve_parameters(sec1: &[u8], cert_der: &[u8]) -> Result<Vec<u8>, OmkError> {
    let layout = sec1_layout(sec1)?;
    if layout.has_parameters(sec1) {
        return Ok(sec1.to_vec());
    }
    let parameters = cert_curve_parameters(cert_der)?;
    let mut body = Vec::with_capacity(layout.body_end - layout.body_start + parameters.len() + 4);
    body.extend_from_slice(
        sec1.get(layout.body_start..layout.after_private_key)
            .ok_or(OmkError::InvalidDer)?,
    );
    body.extend_from_slice(&der_tlv(0xA0, parameters));
    body.extend_from_slice(
        sec1.get(layout.after_private_key..layout.body_end)
            .ok_or(OmkError::InvalidDer)?,
    );
    Ok(der_tlv(0x30, &body))
}

/// Extract the named-curve OID TLV from the leaf certificate's
/// SubjectPublicKeyInfo AlgorithmIdentifier.
fn cert_curve_parameters(cert_der: &[u8]) -> Result<&[u8], OmkError> {
    let (tag, cert_body, next) = tlv_at(cert_der, 0)?;
    if tag != 0x30 || next != cert_der.len() {
        return Err(OmkError::InvalidDer);
    }
    let (tbs_tag, tbs, _) = tlv_at(cert_body, 0)?;
    if tbs_tag != 0x30 {
        return Err(OmkError::InvalidDer);
    }
    let mut rest = tbs;
    let (first_tag, _, first_next) = tlv_at(rest, 0)?;
    if first_tag == 0xA0 {
        rest = rest.get(first_next..).ok_or(OmkError::InvalidDer)?;
    }
    let (serial_tag, _, serial_next) = tlv_at(rest, 0)?;
    if serial_tag != 0x02 {
        return Err(OmkError::InvalidDer);
    }
    rest = rest.get(serial_next..).ok_or(OmkError::InvalidDer)?;
    // signature, issuer, validity, subject: four SEQUENCE values.
    for _ in 0..4 {
        let (field_tag, _, field_next) = tlv_at(rest, 0)?;
        if field_tag != 0x30 {
            return Err(OmkError::InvalidDer);
        }
        rest = rest.get(field_next..).ok_or(OmkError::InvalidDer)?;
    }
    let (spki_tag, spki, _) = tlv_at(rest, 0)?;
    if spki_tag != 0x30 {
        return Err(OmkError::InvalidDer);
    }
    let (algorithm_tag, algorithm, _) = tlv_at(spki, 0)?;
    if algorithm_tag != 0x30 {
        return Err(OmkError::InvalidDer);
    }
    let (oid_tag, oid, oid_next) = tlv_at(algorithm, 0)?;
    if oid_tag != 0x06 || oid != ID_EC_PUBLIC_KEY_OID {
        return Err(OmkError::MissingCurve);
    }
    let (curve_tag, _, curve_next) = tlv_at(algorithm, oid_next)?;
    if curve_tag != 0x06 || curve_next != algorithm.len() {
        return Err(OmkError::MissingCurve);
    }
    algorithm.get(oid_next..).ok_or(OmkError::InvalidDer)
}

fn certificate_der(xml: &str, certificate: &Element) -> Result<Vec<u8>, OmkError> {
    let text = element_text(xml, certificate)?;
    let (label, der) = decode_pem(text)?;
    if label != "CERTIFICATE" {
        return Err(OmkError::InvalidPem);
    }
    Ok(der)
}

#[cfg(test)]
mod tests {
    use super::*;

    const BUNDLED_KEYBOX: &str = include_str!("../builtin/tricky_store/keybox.xml");
    const BUNDLED_OMK: &str = include_str!("../builtin/tricky_store/keybox-omk.xml");
    const CURVE_MARKER: &[u8] = &[
        0xA0, 0x0A, 0x06, 0x08, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07,
    ];

    fn pem_body_flat(xml: &str, label: &str) -> Vec<String> {
        let begin = format!("-----BEGIN {label}-----");
        let end = format!("-----END {label}-----");
        let mut bodies = Vec::new();
        let mut rest = xml;
        while let Some(start) = rest.find(&begin) {
            let after_begin = &rest[start + begin.len()..];
            let Some(finish) = after_begin.find(&end) else {
                break;
            };
            let body: String = after_begin[..finish]
                .chars()
                .filter(|ch| !ch.is_whitespace())
                .collect();
            bodies.push(body);
            rest = &after_begin[finish + end.len()..];
        }
        bodies
    }

    fn strip_rsa_span(xml: &str) -> String {
        let mut output = String::with_capacity(xml.len());
        let mut rest = xml;
        loop {
            let Some(start) = rest.find("<Key algorithm=\"rsa\">") else {
                output.push_str(rest);
                break;
            };
            output.push_str(&rest[..start]);
            let after = &rest[start..];
            let Some(end) = after.find("</Key>") else {
                output.push_str(after);
                break;
            };
            rest = &after[end + "</Key>".len()..];
        }
        output
    }

    fn contains_marker(data: &[u8], marker: &[u8]) -> bool {
        data.windows(marker.len()).any(|window| window == marker)
    }

    fn base64_body_to_der(body: &str) -> Vec<u8> {
        base64_decode(body).expect("fixture base64 must decode")
    }

    #[test]
    fn bundled_ec_rsa_keybox_derives_ec_only_sec1() {
        let derived = derive_omk_details(BUNDLED_KEYBOX).expect("bundled keybox must derive");
        let xml = &derived.xml;
        assert_eq!(derived.rsa_removed, 1);
        assert!(derived.key_converted);
        assert_eq!(derived.algorithm, "ecdsa");
        assert!(!xml.contains("algorithm=\"rsa\""));
        assert!(!xml.contains("BEGIN PRIVATE KEY"));
        assert!(xml.contains("BEGIN EC PRIVATE KEY"));
        assert_eq!(xml.matches("<Key ").count(), 1);
        assert_eq!(xml.matches("<Keybox ").count(), 1);
        assert_eq!(xml.matches("<Keybox").count(), 1);
        assert!(xml.contains("<NumberOfKeyboxes>1</NumberOfKeyboxes>"));
        assert!(xml.contains("<NumberOfCertificates>3</NumberOfCertificates>"));
        let device_id = "Yurikey58. Valid keybox. Join my group: t.me/yuriiroot";
        assert!(xml.contains(&format!("<Keybox DeviceID=\"{device_id}\">")));

        // The converted EC key and all certificates are byte-identical to the
        // release-gated bundled `keybox-omk.xml` fixture (which uses CRLF
        // formatting, so compare the decoded PEM bodies, not the whole file).
        assert_eq!(
            pem_body_flat(xml, "EC PRIVATE KEY"),
            pem_body_flat(BUNDLED_OMK, "EC PRIVATE KEY")
        );
        assert_eq!(
            pem_body_flat(xml, "CERTIFICATE"),
            pem_body_flat(BUNDLED_OMK, "CERTIFICATE")
        );
        let key_der = base64_body_to_der(&pem_body_flat(xml, "EC PRIVATE KEY")[0]);
        assert!(contains_marker(&key_der, CURVE_MARKER));
        assert_eq!(
            pem_body_flat(xml, "CERTIFICATE").len(),
            pem_body_flat(BUNDLED_OMK, "CERTIFICATE").len()
        );
    }

    #[test]
    fn already_ec_only_sec1_document_is_preserved_byte_for_byte() {
        let derived = derive_omk_details(BUNDLED_OMK).expect("bundled OMK must derive");
        assert_eq!(derived.xml, BUNDLED_OMK);
        assert_eq!(derived.rsa_removed, 0);
        assert!(!derived.key_converted);
        assert_eq!(derived.algorithm, "ecdsa");
    }

    #[test]
    fn manager_ec_only_live_and_pool_source_derive_the_same_bytes() {
        // Manager `ecOnlyXml()` strips RSA and leaves the EC key as PKCS#8;
        // that stripped document is what `ta-enhanced set-custom` writes as
        // the live keybox. `ecOnlySec1Xml(candidate)` then derives the OMK
        // target from the RSA-bearing candidate. Both paths must agree byte
        // for byte or `xudc keybox check` can never pass on manager writes.
        let live_after_manager = strip_rsa_span(BUNDLED_KEYBOX);
        assert!(!live_after_manager.contains("algorithm=\"rsa\""));
        assert!(live_after_manager.contains("BEGIN PRIVATE KEY"));
        let from_pool = derive_omk(BUNDLED_KEYBOX).expect("pool source derives");
        let from_live = derive_omk(&live_after_manager).expect("live derives");
        assert_eq!(from_live, from_pool);
        assert!(from_live.contains("BEGIN EC PRIVATE KEY"));
    }

    #[test]
    fn sec1_without_curve_parameters_gets_them_restored() {
        let key_body = &pem_body_flat(BUNDLED_OMK, "EC PRIVATE KEY")[0];
        let original = base64_body_to_der(key_body);
        assert!(contains_marker(&original, CURVE_MARKER));
        let (tag, body_start, body_end, next) = read_tlv(&original, 0).expect("SEC1 sequence");
        assert_eq!(tag, 0x30);
        assert_eq!(next, original.len());
        let body = &original[body_start..body_end];
        let position = body
            .windows(CURVE_MARKER.len())
            .position(|window| window == CURVE_MARKER)
            .expect("fixture carries named-curve parameters");
        let mut stripped = Vec::new();
        stripped.extend_from_slice(&body[..position]);
        stripped.extend_from_slice(&body[position + CURVE_MARKER.len()..]);
        let stripped_der = der_tlv(0x30, &stripped);
        assert!(!contains_marker(&stripped_der, CURVE_MARKER));

        let no_params_pem = encode_ec_private_key_pem(&stripped_der);
        let key_start = BUNDLED_OMK
            .find("<PrivateKey format=\"pem\">")
            .expect("private key start");
        let key_content_start = key_start + "<PrivateKey format=\"pem\">".len();
        let key_end = BUNDLED_OMK.find("</PrivateKey>").expect("private key end");
        let modified = format!(
            "{}{}{}",
            &BUNDLED_OMK[..key_content_start],
            format!("\n{no_params_pem}\n"),
            &BUNDLED_OMK[key_end..]
        );
        let derived = derive_omk_details(&modified).expect("SEC1 without params derives");
        assert!(derived.key_converted);
        assert_eq!(pem_body_flat(&derived.xml, "EC PRIVATE KEY")[0], *key_body);
    }

    #[test]
    fn rsa_only_or_unknown_algorithm_is_rejected() {
        let rsa_only = BUNDLED_KEYBOX.replace("algorithm=\"ecdsa\"", "algorithm=\"rsa\"");
        assert!(matches!(
            derive_omk_details(&rsa_only),
            Err(OmkError::NoEcKey)
        ));
        let unknown = BUNDLED_KEYBOX.replacen("algorithm=\"ecdsa\"", "algorithm=\"dsa\"", 1);
        assert!(matches!(
            derive_omk_details(&unknown),
            Err(OmkError::UnsupportedAlgorithm)
        ));
    }

    #[test]
    fn multi_box_pool_is_rejected() {
        let box_start = BUNDLED_KEYBOX
            .find("<Keybox")
            .expect("bundled keybox has Keybox");
        let box_end = BUNDLED_KEYBOX
            .find("</Keybox>")
            .expect("bundled keybox closes")
            + "</Keybox>".len();
        let one_box = &BUNDLED_KEYBOX[box_start..box_end];
        let two_boxes = format!(
            "<AndroidAttestation><NumberOfKeyboxes>2</NumberOfKeyboxes>{one_box}{one_box}</AndroidAttestation>"
        );
        let error = derive_omk(&two_boxes).expect_err("multi-box pools must fail");
        assert_eq!(error, OmkError::MultipleKeyboxes);
        assert_eq!(error.reason(), "multi-box");

        let wrong_count = BUNDLED_KEYBOX.replacen(
            "<NumberOfKeyboxes>1</NumberOfKeyboxes>",
            "<NumberOfKeyboxes>2</NumberOfKeyboxes>",
            1,
        );
        assert!(matches!(
            derive_omk_details(&wrong_count),
            Err(OmkError::BadKeyboxCount)
        ));
    }

    #[test]
    fn algorithm_case_variants_are_normalized() {
        let upper = BUNDLED_KEYBOX.replacen("algorithm=\"ecdsa\"", "algorithm=\"ECDSA\"", 1);
        let derived = derive_omk_details(&upper).expect("uppercase ECDSA derives");
        assert_eq!(derived.algorithm, "ecdsa");
        assert!(derived.xml.contains("<Key algorithm=\"ecdsa\">"));
        assert!(!derived.xml.contains("algorithm=\"ECDSA\""));
        assert_eq!(
            derive_omk(&upper).unwrap(),
            derive_omk(BUNDLED_KEYBOX).unwrap()
        );
    }

    #[test]
    fn consistency_requires_both_copies_to_match_derived_bytes() {
        let live = strip_rsa_span(BUNDLED_KEYBOX);
        let derived = derive_omk(&live).expect("live derives");
        let report = consistency(live.as_bytes(), derived.as_bytes(), derived.as_bytes())
            .expect("consistency derives");
        assert!(report.is_consistent());
        assert_eq!(report.derived_sha256, report.carrier_sha256);
        assert_eq!(report.derived_sha256, report.target_sha256);

        let stale_carrier =
            consistency(live.as_bytes(), BUNDLED_OMK.as_bytes(), derived.as_bytes())
                .expect("consistency derives");
        assert!(!stale_carrier.carrier_matches);
        assert!(stale_carrier.target_matches);
        assert!(!stale_carrier.is_consistent());

        let stale_target = consistency(live.as_bytes(), derived.as_bytes(), BUNDLED_OMK.as_bytes())
            .expect("consistency derives");
        assert!(stale_target.carrier_matches);
        assert!(!stale_target.target_matches);
        assert!(!stale_target.is_consistent());

        let missing =
            consistency(live.as_bytes(), derived.as_bytes(), b"").expect("consistency derives");
        assert!(!missing.target_matches);
    }

    #[test]
    fn consistency_reports_multi_box_live_as_underivable() {
        let two_boxes = format!(
            "<AndroidAttestation><NumberOfKeyboxes>2</NumberOfKeyboxes>{}{}</AndroidAttestation>",
            {
                let start = BUNDLED_OMK.find("<Keybox").unwrap();
                let end = BUNDLED_OMK.find("</Keybox>").unwrap() + "</Keybox>".len();
                &BUNDLED_OMK[start..end]
            },
            {
                let start = BUNDLED_OMK.find("<Keybox").unwrap();
                let end = BUNDLED_OMK.find("</Keybox>").unwrap() + "</Keybox>".len();
                &BUNDLED_OMK[start..end]
            }
        );
        let error = consistency(two_boxes.as_bytes(), b"x", b"y").expect_err("multi-box fails");
        assert_eq!(error, OmkError::MultipleKeyboxes);
        let error = consistency(&[0xFF, 0xFE], b"x", b"y").expect_err("invalid UTF-8 fails");
        assert_eq!(error, OmkError::InvalidUtf8);
    }

    #[test]
    fn write_atomic_replaces_existing_file() {
        let dir = tempfile::tempdir().expect("tempdir");
        let destination = dir.path().join("keybox-omk.xml");
        write_atomic(&destination, b"first").expect("first write");
        assert_eq!(fs::read(&destination).unwrap(), b"first");
        write_atomic(&destination, b"second").expect("replace write");
        assert_eq!(fs::read(&destination).unwrap(), b"second");
        let leftovers: Vec<_> = fs::read_dir(dir.path())
            .unwrap()
            .filter_map(Result::ok)
            .map(|entry| entry.file_name())
            .collect();
        assert_eq!(leftovers.len(), 1);
    }
}
