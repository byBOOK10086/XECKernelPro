use std::path::Path;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use anyhow::{anyhow, bail, Context, Result};
use base64::Engine;
use serde::Serialize;
use tracing::warn;
use x509_parser::prelude::*;

const GOOGLE_STATUS_URL: &str = "https://android.googleapis.com/attestation/status";
const REVOCATION_TIMEOUT: Duration = Duration::from_secs(12);
const REVOCATION_CACHE_TTL: Duration = Duration::from_secs(60);
const MAX_KEYBOX_BYTES: usize = 1_048_576;
const MAX_PEM_BODY_BYTES: usize = 65_536;
const PRE_NTP_EPOCH_SECS: u64 = 1_577_836_800;

const ROOT_GOOGLE_PEM: &[u8] = include_bytes!("roots/google.pem");
// XECKernel Pro 本地新增（2026-11-10）：2025 年起 Google 给"远程配置（RKP）"设备发的
// 证书链挂在 CN=Key Attestation CA1（EC P-384, 2025-07-17 ~ 2035-07-15）下，它**不是**
// 上游唯一登记的那张 RSA-4096 "Google Hardware Attestation Root"。缺这一条时，一个
// 完全合法的 RKP keybox 会被判成 "root certificate not recognized" ⇒ `keybox validate`
// 失败、daemon 的自动拉取也会把它丢掉（本项目下发的正是这类箱子）。
// 锚点取自 Google 官方根证书清单，与本项目 `common/keybox_roots.txt` 第 3 条、以及
// 内置验机工具的 GOOGLE_RKP_ROOT_PUBLIC_KEY 是同一把公钥。
const ROOT_GOOGLE_RKP_PEM: &[u8] = include_bytes!("roots/google_rkp.pem");
const ROOT_AOSP_EC_PEM: &[u8] = include_bytes!("roots/aosp_ec.pem");
const ROOT_AOSP_RSA_PEM: &[u8] = include_bytes!("roots/aosp_rsa.pem");
const ROOT_KNOX_PEM: &[u8] = include_bytes!("roots/knox.pem");
const EMBEDDED_REVOCATION: &[u8] = include_bytes!("roots/status.json");

const OID_RSA_SHA1: &str = "1.2.840.113549.1.1.5";
const OID_RSA_SHA256: &str = "1.2.840.113549.1.1.11";
const OID_RSA_SHA384: &str = "1.2.840.113549.1.1.12";
const OID_RSA_SHA512: &str = "1.2.840.113549.1.1.13";
const OID_ECDSA_SHA1: &str = "1.2.840.10045.4.1";
const OID_ECDSA_SHA256: &str = "1.2.840.10045.4.3.2";
const OID_ECDSA_SHA384: &str = "1.2.840.10045.4.3.3";
const OID_ECDSA_SHA512: &str = "1.2.840.10045.4.3.4";
const OID_CURVE_P256: &str = "1.2.840.10045.3.1.7";
const OID_CURVE_P384: &str = "1.3.132.0.34";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum KeyboxRootType {
    Google,
    /// Google RKP 树根（CN=Key Attestation CA1, EC P-384）。本地新增，理由见
    /// [ROOT_GOOGLE_RKP_PEM] 上的注释。
    GoogleRkp,
    AospEc,
    AospRsa,
    Knox,
    Unknown,
}

impl KeyboxRootType {
    pub fn as_snake_case(self) -> &'static str {
        match self {
            Self::Google => "google",
            Self::GoogleRkp => "google_rkp",
            Self::AospEc => "aosp_ec",
            Self::AospRsa => "aosp_rsa",
            Self::Knox => "knox",
            Self::Unknown => "unknown",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RevocationSource {
    Online,
    Embedded,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum KeyMatch {
    Matched,
    Mismatched,
    Skipped,
}

#[derive(Debug, Serialize)]
pub struct KeyReport {
    pub keybox_index: usize,
    pub key_index: usize,
    pub algorithm: String,
    pub device_id: String,
    pub leaf_serial: String,
    pub leaf_subject: String,
    pub not_before: String,
    pub not_after: String,
    /// 叶子证书距现在的整日数（负值=已过期）。检测侧最关心这一项：keybox 一旦过期，
    /// 所有伪造链都会带一张过期叶子，验机工具必然报"证书已过期"，所以路由策略要按它来。
    pub days_left: i64,
    pub validity_ok: bool,
    pub chain_valid: bool,
    pub chain_len: usize,
    pub root_type: KeyboxRootType,
    pub key_match: KeyMatch,
    pub revocation_reason: Option<String>,
    pub revocation_serial: Option<String>,
    pub errors: Vec<String>,
    pub ok: bool,
}

#[derive(Debug, Serialize)]
pub struct ValidationReport {
    pub ok: bool,
    /// 所有通过校验的密钥里最短的叶子剩余天数。`None` = 没有可用的键。
    pub leaf_days_left: Option<i64>,
    /// 叶子 14 天内到期：此后继续伪造只会给验机工具递"过期证书"这一条硬证据。
    pub expires_soon: bool,
    pub revocation_source: RevocationSource,
    pub revocation_online_error: Option<String>,
    pub keys: Vec<KeyReport>,
    pub errors: Vec<String>,
}

impl ValidationReport {
    pub fn failure_summary(&self) -> String {
        self.errors
            .iter()
            .cloned()
            .chain(self.keys.iter().filter(|key| !key.ok).map(|key| {
                format!(
                    "Keybox#{}/Key#{} ({}): {}",
                    key.keybox_index,
                    key.key_index,
                    key.algorithm,
                    key.errors.join("; ")
                )
            }))
            .collect::<Vec<_>>()
            .join(" | ")
    }
}

/// keybox 到期告警窗口（天）。低于它就不再让验机工具走伪造链。
pub const EXPIRY_WARN_DAYS: i64 = 14;

fn days_until(unix_secs: i64) -> i64 {
    let now = ASN1Time::now().timestamp();
    (unix_secs - now).div_euclid(86_400)
}

pub fn validate_full(data: &[u8]) -> Result<ValidationReport> {
    validate_full_with_revocation(data, load_revocation())
}

/// 离线校验：只用内置吊销表，不联网、不等待。
///
/// 开机路径与周期性健康检查必须走这条：`load_revocation()` 断网时最多会卡 12 秒，
/// 把它放进 `service.sh` 的开机流程等于让开机等一次网络超时。
pub fn validate_full_offline(data: &[u8]) -> Result<ValidationReport> {
    validate_full_with_revocation(data, embedded_revocation())
}

fn embedded_revocation() -> Revocation {
    let data = serde_json::from_slice(EMBEDDED_REVOCATION)
        .unwrap_or_else(|_| serde_json::json!({"entries": {}}));
    Revocation {
        source: RevocationSource::Embedded,
        online_error: None,
        data,
    }
}

fn validate_full_with_revocation(data: &[u8], revocation: Revocation) -> Result<ValidationReport> {
    validate_with_anchors(data, revocation, trust_anchors())
}

fn validate_with_anchors(
    data: &[u8],
    revocation: Revocation,
    anchors: &[(KeyboxRootType, Vec<u8>)],
) -> Result<ValidationReport> {
    if data.is_empty() {
        bail!("keybox data is empty");
    }
    if data.len() > MAX_KEYBOX_BYTES {
        bail!(
            "keybox data exceeds {MAX_KEYBOX_BYTES} byte cap ({} bytes)",
            data.len()
        );
    }
    let xml = std::str::from_utf8(data).context("keybox data is not valid UTF-8")?;

    check_xml_document(xml)?;
    let attestation: xml_model::AndroidAttestation = quick_xml::de::from_str(xml)
        .map_err(|error| anyhow!("keybox XML parse failed: {error}"))?;
    if attestation.keyboxes.is_empty() {
        bail!("no <Keybox> elements found");
    }

    let entries_map = revocation
        .data
        .get("entries")
        .and_then(serde_json::Value::as_object)
        .cloned()
        .unwrap_or_default();

    let mut errors = Vec::new();
    check_declared_count(
        attestation.declared.as_ref(),
        attestation.keyboxes.len(),
        "NumberOfKeyboxes",
        &mut errors,
    );
    let mut keys = Vec::new();
    for (kb_idx, keybox) in attestation.keyboxes.iter().enumerate() {
        if keybox.keys.is_empty() {
            errors.push(format!("Keybox#{} has no Key elements", kb_idx + 1));
        }
        for (k_idx, key) in keybox.keys.iter().enumerate() {
            keys.push(check_key(
                kb_idx + 1,
                k_idx + 1,
                keybox,
                key,
                &entries_map,
                anchors,
            ));
        }
    }
    if keys.is_empty() {
        bail!("no <Key> elements found in any <Keybox>");
    }

    // Callers install the entire document; one healthy key cannot approve its siblings.
    let ok = errors.is_empty() && keys.iter().all(|k| k.ok);
    let leaf_days_left = ok.then(|| keys.iter().map(|k| k.days_left).min()).flatten();
    let expires_soon = leaf_days_left
        .map(|days| days < EXPIRY_WARN_DAYS)
        .unwrap_or(true);
    Ok(ValidationReport {
        ok,
        leaf_days_left,
        expires_soon,
        revocation_source: revocation.source,
        revocation_online_error: revocation.online_error,
        keys,
        errors,
    })
}

fn check_xml_document(xml: &str) -> Result<()> {
    use quick_xml::events::Event;
    let mut reader = quick_xml::Reader::from_str(xml);
    let mut depth = 0usize;
    let mut seen_root = false;
    loop {
        let event = reader
            .read_event()
            .map_err(|error| anyhow!("keybox XML parse failed: {error}"))?;
        match event {
            Event::Start(ref tag) | Event::Empty(ref tag) => {
                if depth == 0 {
                    if seen_root || tag.name().as_ref() != b"AndroidAttestation" {
                        bail!("keybox XML must have exactly one AndroidAttestation root");
                    }
                    seen_root = true;
                }
                if matches!(event, Event::Start(_)) {
                    depth += 1;
                }
            }
            Event::End(_) => {
                depth = depth
                    .checked_sub(1)
                    .ok_or_else(|| anyhow!("keybox XML has an unexpected closing element"))?
            }
            Event::Text(text) if depth == 0 && !text.iter().all(u8::is_ascii_whitespace) => {
                bail!("keybox XML has text outside its root");
            }
            Event::CData(_) if depth == 0 => bail!("keybox XML has CDATA outside its root"),
            Event::DocType(_) => bail!("keybox XML DTDs are not supported"),
            Event::Eof => {
                if !seen_root || depth != 0 {
                    bail!("keybox XML has a missing or unclosed root element");
                }
                return Ok(());
            }
            _ => {}
        }
    }
}

pub fn validate(data: &[u8]) -> Result<()> {
    let report = validate_full(data)?;
    if report.ok {
        return Ok(());
    }
    bail!("keybox validation failed: {}", report.failure_summary())
}

pub fn validate_file(path: &Path) -> Result<()> {
    let data =
        std::fs::read(path).with_context(|| format!("reading keybox file {}", path.display()))?;
    validate(&data)
}

pub fn validate_file_full(path: &Path) -> Result<ValidationReport> {
    let data =
        std::fs::read(path).with_context(|| format!("reading keybox file {}", path.display()))?;
    validate_full(&data)
}

pub fn validate_file_full_offline(path: &Path) -> Result<ValidationReport> {
    let data =
        std::fs::read(path).with_context(|| format!("reading keybox file {}", path.display()))?;
    validate_full_offline(&data)
}

mod xml_model {
    use serde::Deserialize;

    #[derive(Debug, Deserialize)]
    pub struct AndroidAttestation {
        #[serde(rename = "NumberOfKeyboxes", default)]
        pub declared: Option<TextNode>,
        #[serde(rename = "Keybox", default)]
        pub keyboxes: Vec<Keybox>,
    }

    #[derive(Debug, Deserialize)]
    pub struct Keybox {
        #[serde(rename = "@DeviceID", default)]
        pub device_id: String,
        #[serde(rename = "Key", default)]
        pub keys: Vec<Key>,
    }

    #[derive(Debug, Deserialize)]
    pub struct Key {
        #[serde(rename = "@algorithm", default)]
        pub algorithm: String,
        #[serde(rename = "PrivateKey", default)]
        pub private_key: Option<TextNode>,
        #[serde(rename = "CertificateChain", default)]
        pub chain: Option<CertificateChain>,
    }

    #[derive(Debug, Deserialize)]
    pub struct TextNode {
        #[serde(rename = "$text", default)]
        pub text: String,
    }

    #[derive(Debug, Deserialize)]
    pub struct CertificateChain {
        #[serde(rename = "NumberOfCertificates", default)]
        pub declared: Option<TextNode>,
        #[serde(rename = "Certificate", default)]
        pub certificates: Vec<Certificate>,
    }

    #[derive(Debug, Deserialize)]
    pub struct Certificate {
        #[serde(rename = "@format", default)]
        pub format: String,
        #[serde(rename = "$text", default)]
        pub text: String,
    }
}

fn check_declared_count(
    declared: Option<&xml_model::TextNode>,
    actual: usize,
    name: &str,
    errors: &mut Vec<String>,
) {
    let Some(node) = declared else {
        errors.push(format!("{name} is missing"));
        return;
    };
    match node.text.trim().parse::<usize>() {
        Ok(count) if count == actual => {}
        Ok(count) => errors.push(format!(
            "{name} declared={count} differs from actual={actual}"
        )),
        Err(_) => errors.push(format!("{name} must be a non-negative integer")),
    }
}

fn check_key(
    keybox_index: usize,
    key_index: usize,
    keybox: &xml_model::Keybox,
    key: &xml_model::Key,
    entries: &serde_json::Map<String, serde_json::Value>,
    anchors: &[(KeyboxRootType, Vec<u8>)],
) -> KeyReport {
    let device_id = if keybox.device_id.is_empty() {
        "Unknown".to_string()
    } else {
        keybox.device_id.clone()
    };
    let algorithm = if key.algorithm.is_empty() {
        "Unknown".to_string()
    } else {
        key.algorithm.clone()
    };

    let mut report = KeyReport {
        keybox_index,
        key_index,
        algorithm: algorithm.clone(),
        device_id: device_id.clone(),
        leaf_serial: String::new(),
        leaf_subject: String::new(),
        not_before: String::new(),
        not_after: String::new(),
        days_left: 0,
        validity_ok: false,
        chain_valid: false,
        chain_len: 0,
        root_type: KeyboxRootType::Unknown,
        key_match: KeyMatch::Skipped,
        revocation_reason: None,
        revocation_serial: None,
        errors: Vec::new(),
        ok: false,
    };

    let chain = match &key.chain {
        Some(c) => c,
        None => {
            report.errors.push("missing CertificateChain".to_string());
            return report;
        }
    };

    let mut pem_certs = Vec::new();
    for (index, cert) in chain.certificates.iter().enumerate() {
        if !cert.format.eq_ignore_ascii_case("pem") || cert.text.trim().is_empty() {
            report.errors.push(format!(
                "certificate #{} must contain non-empty PEM data with format=pem",
                index + 1
            ));
        }
        pem_certs.push(cert.text.trim().to_string());
    }
    if pem_certs.is_empty() {
        report
            .errors
            .push("no Certificate[@format=\"pem\"] entries in chain".to_string());
        return report;
    }

    let der_certs = match decode_pem_chain(&pem_certs) {
        Ok(v) => v,
        Err(e) => {
            report.errors.push(format!("PEM decode failed: {e:#}"));
            return report;
        }
    };
    report.chain_len = der_certs.len();

    check_declared_count(
        chain.declared.as_ref(),
        der_certs.len(),
        "NumberOfCertificates",
        &mut report.errors,
    );

    let parsed: Result<Vec<X509Certificate<'_>>> = der_certs
        .iter()
        .enumerate()
        .map(|(idx, der)| {
            let (remaining, cert) = X509Certificate::from_der(der)
                .map_err(|e| anyhow!("certificate #{} ASN.1 parse failed: {}", idx + 1, e))?;
            if !remaining.is_empty() {
                bail!("certificate #{} has trailing DER data", idx + 1);
            }
            Ok(cert)
        })
        .collect();
    let certs = match parsed {
        Ok(v) => v,
        Err(e) => {
            report.errors.push(e.to_string());
            return report;
        }
    };

    let (Some(leaf), Some(root)) = (certs.first(), certs.last()) else {
        report
            .errors
            .push("certificate chain is empty after parsing".to_string());
        return report;
    };

    report.leaf_serial = format!("{:x}", leaf.tbs_certificate.serial);
    report.leaf_subject = leaf.subject().to_string();
    report.not_before = leaf.validity().not_before.to_string();
    report.not_after = leaf.validity().not_after.to_string();
    report.days_left = days_until(leaf.validity().not_after.timestamp());
    report.validity_ok = check_validity(leaf, &mut report.errors);
    // XECKernel Pro 本地新增：链上其余证书的有效期也要验（见 within_validity 注释）。
    for (idx, cert) in certs.iter().enumerate().skip(1) {
        if !within_validity(cert) {
            report.validity_ok = false;
            report.errors.push(format!(
                "certificate #{} is outside its validity window",
                idx + 1
            ));
        }
    }

    if certs.len() < 2 {
        report
            .errors
            .push("certificate chain has fewer than 2 entries (needs leaf + root)".to_string());
    } else {
        match verify_chain(&certs) {
            Ok(()) => report.chain_valid = true,
            Err(e) => report
                .errors
                .push(format!("chain verification failed: {e:#}")),
        }
    }

    report.root_type = detect_root_type(root, anchors);
    if report.root_type == KeyboxRootType::Unknown {
        report
            .errors
            .push("root certificate not recognized (Google/AOSP-EC/AOSP-RSA/Knox)".to_string());
    } else if let Err(e) = verify_link(root, root) {
        report
            .errors
            .push(format!("root self-signature failed: {e}"));
        report.chain_valid = false;
    }

    report.key_match = match key.private_key.as_ref().map(|n| n.text.trim()) {
        Some(pem) if !pem.is_empty() => match_private_key(pem, leaf, &mut report.errors),
        _ => {
            report
                .errors
                .push("missing or empty PrivateKey".to_string());
            KeyMatch::Skipped
        }
    };
    if report.key_match == KeyMatch::Mismatched {
        report
            .errors
            .push("private key could not be matched to the leaf certificate".to_string());
    }

    let leaf_algorithm = leaf.public_key().algorithm.algorithm.to_id_string();
    let algorithm_matches = match key.algorithm.trim().to_ascii_lowercase().as_str() {
        "ec" | "ecdsa" => leaf_algorithm == "1.2.840.10045.2.1",
        "rsa" => leaf_algorithm == "1.2.840.113549.1.1.1",
        _ => false,
    };
    if !algorithm_matches {
        report
            .errors
            .push("Key algorithm is unsupported or does not match the leaf public key".to_string());
    }

    if let Some((sn, reason)) = lookup_revocation(&certs, entries) {
        report
            .errors
            .push(format!("certificate serial {sn} is revoked: {reason}"));
        report.revocation_serial = Some(sn);
        report.revocation_reason = Some(reason);
    }

    report.ok = report.chain_valid
        && report.validity_ok
        && report.root_type != KeyboxRootType::Unknown
        && report.key_match == KeyMatch::Matched
        && report.revocation_reason.is_none()
        && report.errors.is_empty();

    report
}

fn check_validity(leaf: &X509Certificate<'_>, errors: &mut Vec<String>) -> bool {
    let now_secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    if now_secs < PRE_NTP_EPOCH_SECS {
        errors
            .push("system clock pre-2020; certificate validity cannot be established".to_string());
        return false;
    }
    let now = ASN1Time::now();
    let v = leaf.validity();
    let valid = v.not_before <= now && now <= v.not_after;
    if !valid {
        errors.push("leaf certificate is outside its validity window".to_string());
    }
    valid
}

/// Check the remaining certificates without adding per-certificate diagnostics.
///
/// XECKernel Pro 本地新增（2026-11-10）：上游只验**叶子**证书的有效期，
/// `verify_chain` 又只比签名和 issuer/subject ⇒ 一份"签名链完整、但中间证书或根证书
/// 已经过期"的箱子会被判 `validity_ok = true`。这里把链上其余证书也验一遍。
fn within_validity(cert: &X509Certificate<'_>) -> bool {
    let now_secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    if now_secs < PRE_NTP_EPOCH_SECS {
        return false;
    }
    let now = ASN1Time::now();
    let v = cert.validity();
    v.not_before <= now && now <= v.not_after
}

fn verify_chain(certs: &[X509Certificate<'_>]) -> Result<()> {
    for (idx, window) in certs.windows(2).enumerate() {
        let son = &window[0];
        let father = &window[1];
        verify_link(son, father).with_context(|| format!("hop {} -> {}", idx, idx + 1))?;
    }
    Ok(())
}

fn verify_link(son: &X509Certificate<'_>, father: &X509Certificate<'_>) -> Result<()> {
    let issuer_raw = son.tbs_certificate.issuer.as_raw();
    let subject_raw = father.tbs_certificate.subject.as_raw();
    if issuer_raw != subject_raw {
        bail!(
            "issuer/subject DER mismatch: son issuer={}, father subject={}",
            son.issuer(),
            father.subject()
        );
    }
    let sig_alg_oid = son.signature_algorithm.algorithm.to_id_string();
    let tbs = son.tbs_certificate.as_ref();
    let sig = son.signature_value.data.as_ref();
    let father_pubkey_inner = father.public_key().subject_public_key.data.as_ref();
    let father_pubkey_alg = &father.public_key().algorithm;

    verify_signature(
        &sig_alg_oid,
        father_pubkey_alg,
        father_pubkey_inner,
        tbs,
        sig,
    )
}

fn verify_signature(
    sig_alg_oid: &str,
    pubkey_alg: &AlgorithmIdentifier<'_>,
    pubkey_inner: &[u8],
    tbs: &[u8],
    sig: &[u8],
) -> Result<()> {
    use ring::signature;

    let do_verify = |alg: &'static dyn signature::VerificationAlgorithm| -> Result<()> {
        signature::UnparsedPublicKey::new(alg, pubkey_inner)
            .verify(tbs, sig)
            .map_err(|_| anyhow!("signature verification failed under {sig_alg_oid}"))
    };

    match sig_alg_oid {
        OID_RSA_SHA1 => do_verify(&signature::RSA_PKCS1_2048_8192_SHA1_FOR_LEGACY_USE_ONLY),
        OID_RSA_SHA256 => do_verify(&signature::RSA_PKCS1_2048_8192_SHA256),
        OID_RSA_SHA384 => do_verify(&signature::RSA_PKCS1_2048_8192_SHA384),
        OID_RSA_SHA512 => do_verify(&signature::RSA_PKCS1_2048_8192_SHA512),
        OID_ECDSA_SHA256 => match curve_oid(pubkey_alg).as_deref() {
            Some(OID_CURVE_P256) => do_verify(&signature::ECDSA_P256_SHA256_ASN1),
            Some(OID_CURVE_P384) => do_verify(&signature::ECDSA_P384_SHA256_ASN1),
            Some(other) => bail!("ECDSA-SHA256 with unsupported curve OID {other}"),
            None => bail!("ECDSA-SHA256 missing curve OID"),
        },
        OID_ECDSA_SHA384 => match curve_oid(pubkey_alg).as_deref() {
            Some(OID_CURVE_P256) => do_verify(&signature::ECDSA_P256_SHA384_ASN1),
            Some(OID_CURVE_P384) => do_verify(&signature::ECDSA_P384_SHA384_ASN1),
            Some(other) => bail!("ECDSA-SHA384 with unsupported curve OID {other}"),
            None => bail!("ECDSA-SHA384 missing curve OID"),
        },
        OID_ECDSA_SHA1 => bail!("ECDSA-SHA1 not supported (ring lacks the verifier)"),
        OID_ECDSA_SHA512 => bail!("ECDSA-SHA512 not supported (ring lacks the verifier)"),
        other => bail!("unsupported signature algorithm OID {other}"),
    }
}

fn curve_oid(alg: &AlgorithmIdentifier<'_>) -> Option<String> {
    let params = alg.parameters.as_ref()?;
    params.as_oid().ok().map(|oid| oid.to_id_string())
}

fn detect_root_type(
    root: &X509Certificate<'_>,
    anchors: &[(KeyboxRootType, Vec<u8>)],
) -> KeyboxRootType {
    for (kind, anchor_spki) in anchors {
        if anchor_spki.as_slice() == root.public_key().raw {
            return *kind;
        }
    }
    KeyboxRootType::Unknown
}

fn trust_anchors() -> &'static [(KeyboxRootType, Vec<u8>)] {
    static CELL: OnceLock<Vec<(KeyboxRootType, Vec<u8>)>> = OnceLock::new();
    CELL.get_or_init(|| {
        let pairs = [
            (KeyboxRootType::Google, ROOT_GOOGLE_PEM),
            (KeyboxRootType::GoogleRkp, ROOT_GOOGLE_RKP_PEM),
            (KeyboxRootType::AospEc, ROOT_AOSP_EC_PEM),
            (KeyboxRootType::AospRsa, ROOT_AOSP_RSA_PEM),
            (KeyboxRootType::Knox, ROOT_KNOX_PEM),
        ];
        pairs
            .iter()
            .filter_map(|(kind, pem_bytes)| match parse_anchor(pem_bytes) {
                Ok(inner) => Some((*kind, inner)),
                Err(e) => {
                    warn!("trust anchor {kind:?} disabled: {e}");
                    None
                }
            })
            .collect()
    })
}

fn parse_anchor(pem_bytes: &[u8]) -> Result<Vec<u8>> {
    let text = std::str::from_utf8(pem_bytes).context("anchor PEM is not valid UTF-8")?;
    let der = decode_pem_body(text).context("anchor PEM body decode failed")?;
    let (remaining, spki) =
        SubjectPublicKeyInfo::from_der(&der).map_err(|e| anyhow!("anchor SPKI parse: {e}"))?;
    if !remaining.is_empty() {
        bail!("anchor SPKI has trailing DER data");
    }
    Ok(spki.raw.to_vec())
}

fn match_private_key(
    private_pem: &str,
    leaf: &X509Certificate<'_>,
    errors: &mut Vec<String>,
) -> KeyMatch {
    let leaf_spki = leaf.public_key().raw;
    let cleaned = strip_pem_indent(private_pem);

    if let Some(verdict) = try_match_rsa(&cleaned, leaf_spki, errors) {
        return verdict;
    }
    if let Some(verdict) = try_match_p256(&cleaned, leaf_spki, errors) {
        return verdict;
    }
    if let Some(verdict) = try_match_p384(&cleaned, leaf_spki, errors) {
        return verdict;
    }

    errors.push(
        "private key present but unparseable (encrypted PKCS#8, unsupported curve, or corrupt)"
            .to_string(),
    );
    KeyMatch::Mismatched
}

fn try_match_rsa(pem: &str, leaf_spki: &[u8], errors: &mut Vec<String>) -> Option<KeyMatch> {
    use rsa::pkcs1::DecodeRsaPrivateKey;
    use rsa::pkcs8::{DecodePrivateKey, EncodePublicKey};
    use rsa::{RsaPrivateKey, RsaPublicKey};

    let priv_key = RsaPrivateKey::from_pkcs8_pem(pem)
        .or_else(|_| RsaPrivateKey::from_pkcs1_pem(pem))
        .ok()?;
    let pub_key = RsaPublicKey::from(&priv_key);
    match pub_key.to_public_key_der() {
        Ok(der) => Some(verdict(der.as_bytes(), leaf_spki)),
        Err(e) => {
            errors.push(format!("RSA public-side DER encode failed: {e}"));
            Some(KeyMatch::Mismatched)
        }
    }
}

fn try_match_p256(pem: &str, leaf_spki: &[u8], errors: &mut Vec<String>) -> Option<KeyMatch> {
    use p256::pkcs8::{DecodePrivateKey, EncodePublicKey};
    // XECKernel Pro 本地修改（2026-11-10）：keybox.xml 里的 EC 私钥普遍是 SEC1
    // （`-----BEGIN EC PRIVATE KEY-----`），不是 PKCS#8。上游只试 PKCS#8 ⇒ 一把完全
    // 匹配的私钥被判成 Mismatched ⇒ 整份 keybox 的 ok=false。SEC1 也要试。
    let priv_key = p256::SecretKey::from_pkcs8_pem(pem)
        .ok()
        .or_else(|| p256::SecretKey::from_sec1_pem(pem).ok())?;
    let pub_key = priv_key.public_key();
    match pub_key.to_public_key_der() {
        Ok(der) => Some(verdict(der.as_bytes(), leaf_spki)),
        Err(e) => {
            errors.push(format!("P-256 public-side DER encode failed: {e}"));
            Some(KeyMatch::Mismatched)
        }
    }
}

fn try_match_p384(pem: &str, leaf_spki: &[u8], errors: &mut Vec<String>) -> Option<KeyMatch> {
    use p384::pkcs8::{DecodePrivateKey, EncodePublicKey};
    // 同 try_match_p256：SEC1 也要接受。
    let priv_key = p384::SecretKey::from_pkcs8_pem(pem)
        .ok()
        .or_else(|| p384::SecretKey::from_sec1_pem(pem).ok())?;
    let pub_key = priv_key.public_key();
    match pub_key.to_public_key_der() {
        Ok(der) => Some(verdict(der.as_bytes(), leaf_spki)),
        Err(e) => {
            errors.push(format!("P-384 public-side DER encode failed: {e}"));
            Some(KeyMatch::Mismatched)
        }
    }
}

fn verdict(derived_spki: &[u8], leaf_spki: &[u8]) -> KeyMatch {
    if derived_spki == leaf_spki {
        KeyMatch::Matched
    } else {
        KeyMatch::Mismatched
    }
}

fn lookup_revocation(
    certs: &[X509Certificate<'_>],
    entries: &serde_json::Map<String, serde_json::Value>,
) -> Option<(String, String)> {
    if entries.is_empty() {
        return None;
    }
    certs.iter().find_map(|cert| {
        let sn = format!("{:x}", cert.tbs_certificate.serial);
        // Google status.json indexes serials as decimal strings; older local
        // feeds may use hexadecimal, so accept both representations.
        let decimal = hex_to_decimal(&sn)?;
        let entry = entries.get(&sn).or_else(|| entries.get(&decimal))?;
        let reason = entry
            .get("reason")
            .and_then(serde_json::Value::as_str)
            .unwrap_or("UNKNOWN")
            .to_string();
        Some((sn, reason))
    })
}

fn hex_to_decimal(hex: &str) -> Option<String> {
    let mut digits = vec![0u8];
    for byte in hex.bytes() {
        let mut carry = match byte {
            b'0'..=b'9' => (byte - b'0') as u16,
            b'a'..=b'f' => (byte - b'a' + 10) as u16,
            b'A'..=b'F' => (byte - b'A' + 10) as u16,
            _ => return None,
        };
        for digit in &mut digits {
            let value = (*digit as u16) * 16 + carry;
            *digit = (value % 10) as u8;
            carry = value / 10;
        }
        while carry != 0 {
            digits.push((carry % 10) as u8);
            carry /= 10;
        }
    }
    while digits.len() > 1 && digits.last() == Some(&0) {
        digits.pop();
    }
    Some(
        digits
            .iter()
            .rev()
            .map(|digit| char::from(b'0' + digit))
            .collect(),
    )
}

#[derive(Clone)]
struct Revocation {
    source: RevocationSource,
    online_error: Option<String>,
    data: serde_json::Value,
}

fn load_revocation() -> Revocation {
    static CACHE: OnceLock<Mutex<Option<(Instant, Revocation)>>> = OnceLock::new();
    let cache = CACHE.get_or_init(|| Mutex::new(None));
    if let Ok(guard) = cache.lock() {
        if let Some((stored_at, rev)) = guard.as_ref() {
            if stored_at.elapsed() < REVOCATION_CACHE_TTL {
                return rev.clone();
            }
        }
    }
    let fresh = match fetch_revocation_online() {
        Ok(json) => Revocation {
            source: RevocationSource::Online,
            online_error: None,
            data: json,
        },
        Err(e) => {
            warn!("revocation online fetch failed, using embedded: {e}");
            let data = serde_json::from_slice(EMBEDDED_REVOCATION)
                .unwrap_or_else(|_| serde_json::json!({"entries": {}}));
            Revocation {
                source: RevocationSource::Embedded,
                online_error: Some(e.to_string()),
                data,
            }
        }
    };
    if let Ok(mut guard) = cache.lock() {
        *guard = Some((Instant::now(), fresh.clone()));
    }
    fresh
}

fn fetch_revocation_online() -> Result<serde_json::Value> {
    let ts = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .context("system clock before epoch")?
        .as_secs();
    let url = format!("{GOOGLE_STATUS_URL}?ts={ts}");
    let agent = ureq::AgentBuilder::new()
        .timeout(REVOCATION_TIMEOUT)
        .build();
    let resp = agent
        .get(&url)
        .set(
            "Cache-Control",
            "max-age=0, no-cache, no-store, must-revalidate",
        )
        .set("Pragma", "no-cache")
        .set("Expires", "0")
        .call()
        .context("revocation HTTP GET failed")?;
    let body = resp.into_string().context("revocation body read failed")?;
    serde_json::from_str(&body).context("revocation JSON parse failed")
}

fn decode_pem_chain(pems: &[String]) -> Result<Vec<Vec<u8>>> {
    pems.iter()
        .enumerate()
        .map(|(idx, pem)| {
            decode_pem_body(pem).with_context(|| format!("certificate #{} PEM decode", idx + 1))
        })
        .collect()
}

fn decode_pem_body(pem: &str) -> Result<Vec<u8>> {
    let mut label = None;
    let mut ended = false;
    let mut body = String::new();
    for line in pem.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if ended {
            bail!("unexpected data after PEM footer");
        }
        if label.is_none() {
            label = trimmed
                .strip_prefix("-----BEGIN ")
                .and_then(|s| s.strip_suffix("-----"))
                .filter(|s| !s.is_empty());
            if label.is_none() {
                bail!("no PEM header found");
            }
        } else if trimmed.starts_with("-----END ") {
            if let Some(label) = label {
                if trimmed != format!("-----END {label}-----") {
                    bail!("PEM footer does not match header");
                }
            } else {
                bail!("PEM footer does not match header");
            }
            ended = true;
        } else {
            if body.len() + trimmed.len() > MAX_PEM_BODY_BYTES {
                bail!("PEM body exceeds {MAX_PEM_BODY_BYTES} byte cap");
            }
            body.push_str(trimmed);
        }
    }
    if !ended || body.is_empty() {
        bail!("PEM is missing its footer or body");
    }
    base64::engine::general_purpose::STANDARD
        .decode(body.as_bytes())
        .context("PEM body base64 decode")
}

fn strip_pem_indent(pem: &str) -> String {
    pem.lines()
        .map(str::trim_start)
        .collect::<Vec<_>>()
        .join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_data_rejected() {
        assert!(validate_full_offline(&[]).is_err());
    }

    #[test]
    fn oversized_data_rejected() {
        let huge = vec![0u8; MAX_KEYBOX_BYTES + 1];
        let err = validate_full_offline(&huge).unwrap_err().to_string();
        assert!(
            err.contains("byte cap"),
            "expected size cap error, got: {err}"
        );
    }

    #[test]
    fn non_utf8_rejected() {
        assert!(validate_full_offline(&[0xff, 0xfe, 0xfd]).is_err());
    }

    #[test]
    fn missing_keybox_rejected() {
        let xml = b"<?xml version=\"1.0\"?><AndroidAttestation></AndroidAttestation>";
        assert!(validate_full_offline(xml).is_err());
    }

    #[test]
    fn trust_anchors_load() {
        let anchors = trust_anchors();
        assert_eq!(anchors.len(), 5, "all 5 trust anchors must parse");
        for (kind, inner) in anchors {
            assert!(!inner.is_empty(), "anchor {kind:?} has empty pubkey inner");
        }
    }

    #[test]
    fn embedded_revocation_parses() {
        let v: serde_json::Value =
            serde_json::from_slice(EMBEDDED_REVOCATION).expect("embedded status.json parses");
        assert!(
            v.get("entries").is_some(),
            "embedded status.json has entries field"
        );
    }

    #[test]
    fn pem_decode_strips_armor() {
        let pem = "-----BEGIN CERTIFICATE-----\nAAEC\n-----END CERTIFICATE-----\n";
        assert_eq!(decode_pem_body(pem).unwrap(), vec![0x00, 0x01, 0x02]);
    }

    #[test]
    fn pem_decode_rejects_missing_header() {
        assert!(decode_pem_body("not pem").is_err());
    }

    #[test]
    fn pem_decode_rejects_oversized_body() {
        let huge = "-".repeat(MAX_PEM_BODY_BYTES + 100);
        let pem = format!("-----BEGIN X-----\n{huge}\n-----END X-----\n");
        assert!(decode_pem_body(&pem).is_err());
    }

    #[test]
    fn pem_indent_stripper_normalizes() {
        let input = "    line1\n  line2\nline3";
        assert_eq!(strip_pem_indent(input), "line1\nline2\nline3");
    }

    #[test]
    fn root_type_snake_case_consistent() {
        assert_eq!(KeyboxRootType::Google.as_snake_case(), "google");
        assert_eq!(KeyboxRootType::GoogleRkp.as_snake_case(), "google_rkp");
        assert_eq!(KeyboxRootType::AospEc.as_snake_case(), "aosp_ec");
        assert_eq!(KeyboxRootType::AospRsa.as_snake_case(), "aosp_rsa");
        assert_eq!(KeyboxRootType::Knox.as_snake_case(), "knox");
        assert_eq!(KeyboxRootType::Unknown.as_snake_case(), "unknown");
    }

    #[test]
    fn ecdsa_p256_self_signed_link_verifies() {
        use rcgen::{
            Certificate, CertificateParams, DistinguishedName, DnType, PKCS_ECDSA_P256_SHA256,
        };

        let mut params = CertificateParams::default();
        params.alg = &PKCS_ECDSA_P256_SHA256;
        params.distinguished_name = DistinguishedName::new();
        params
            .distinguished_name
            .push(DnType::CommonName, "test-leaf");
        let cert = Certificate::from_params(params).expect("rcgen build");
        let der = cert.serialize_der().expect("rcgen serialize");

        let (_, parsed) = X509Certificate::from_der(&der).expect("x509 parse");
        verify_link(&parsed, &parsed).expect("self-signed P-256 link verifies");
    }

    #[test]
    fn unsupported_signature_oid_emits_specific_error() {
        let dummy_alg = AlgorithmIdentifier {
            algorithm: oid_registry::OID_SIG_ED25519,
            parameters: None,
        };
        let err = verify_signature("1.3.101.112", &dummy_alg, &[0u8; 32], b"tbs", b"sig")
            .unwrap_err()
            .to_string();
        assert!(
            err.contains("unsupported signature algorithm OID 1.3.101.112"),
            "expected unsupported-OID error, got: {err}"
        );
    }

    #[test]
    fn p384_key_supports_sha256_and_sha384_signatures() {
        use rcgen::{Certificate, CertificateParams, PKCS_ECDSA_P384_SHA384};
        let pem =
            include_str!("../../../../../tests/keybox-validation/testdata/p384-sha256-cert.pem");
        let der = decode_pem_body(pem).expect("P-384/SHA-256 fixture PEM");
        let (_, parsed) = X509Certificate::from_der(&der).unwrap();
        let issuer_alg = &parsed.public_key().algorithm;
        let curve = curve_oid(issuer_alg);
        assert_eq!(curve.as_deref(), Some(OID_CURVE_P384));
        verify_signature(
            OID_ECDSA_SHA256,
            issuer_alg,
            parsed.public_key().subject_public_key.data.as_ref(),
            parsed.tbs_certificate.as_ref(),
            parsed.signature_value.data.as_ref(),
        )
        .expect("P-384/SHA-256 signatures can be verified with ring");

        let mut params = CertificateParams::default();
        params.alg = &PKCS_ECDSA_P384_SHA384;
        let cert = Certificate::from_params(params).unwrap();
        let der = cert.serialize_der().unwrap();
        let (_, parsed) = X509Certificate::from_der(&der).unwrap();
        verify_link(&parsed, &parsed).expect("P-384/SHA-384 signature verifies");
    }

    #[test]
    fn ecdsa_sha1_emits_ring_limit_error() {
        let dummy_alg = AlgorithmIdentifier {
            algorithm: oid_registry::OID_SIG_ED25519,
            parameters: None,
        };
        let err = verify_signature(OID_ECDSA_SHA1, &dummy_alg, &[0u8; 32], b"tbs", b"sig")
            .unwrap_err()
            .to_string();
        assert!(err.contains("ECDSA-SHA1 not supported"), "got: {err}");
    }

    #[test]
    fn lookup_revocation_finds_serial() {
        use rcgen::{
            Certificate, CertificateParams, DistinguishedName, DnType, SerialNumber,
            PKCS_ECDSA_P256_SHA256,
        };

        let mut params = CertificateParams::default();
        params.alg = &PKCS_ECDSA_P256_SHA256;
        params.serial_number = Some(SerialNumber::from(0xdead_beefu64));
        params.distinguished_name = DistinguishedName::new();
        params
            .distinguished_name
            .push(DnType::CommonName, "rev-test");
        let cert = Certificate::from_params(params).expect("rcgen build");
        let der = cert.serialize_der().expect("rcgen serialize");
        let (_, parsed) = X509Certificate::from_der(&der).expect("x509 parse");

        let mut entries = serde_json::Map::new();
        entries.insert(
            "deadbeef".to_string(),
            serde_json::json!({"reason": "KEY_COMPROMISE"}),
        );

        let result = lookup_revocation(std::slice::from_ref(&parsed), &entries);
        assert_eq!(
            result,
            Some(("deadbeef".to_string(), "KEY_COMPROMISE".to_string()))
        );
    }

    #[test]
    fn lookup_revocation_accepts_google_decimal_serial_keys() {
        use rcgen::{
            Certificate, CertificateParams, DistinguishedName, DnType, SerialNumber,
            PKCS_ECDSA_P256_SHA256,
        };

        let mut params = CertificateParams::default();
        params.alg = &PKCS_ECDSA_P256_SHA256;
        params.serial_number = Some(SerialNumber::from(0xdead_beefu64));
        params.distinguished_name = DistinguishedName::new();
        params
            .distinguished_name
            .push(DnType::CommonName, "decimal-test");
        let cert = Certificate::from_params(params).expect("rcgen build");
        let der = cert.serialize_der().expect("rcgen serialize");
        let (_, parsed) = X509Certificate::from_der(&der).expect("x509 parse");

        let mut entries = serde_json::Map::new();
        entries.insert(
            "3735928559".to_string(),
            serde_json::json!({"reason": "KEY_COMPROMISE"}),
        );
        assert_eq!(
            lookup_revocation(std::slice::from_ref(&parsed), &entries),
            Some(("deadbeef".to_string(), "KEY_COMPROMISE".to_string()))
        );
    }

    #[test]
    fn hex_to_decimal_handles_full_x509_serial_width() {
        assert_eq!(
            hex_to_decimal("ffffffffffffffffffffffffffffffff").as_deref(),
            Some("340282366920938463463374607431768211455")
        );
    }

    #[test]
    fn lookup_revocation_returns_none_when_clean() {
        use rcgen::{
            Certificate, CertificateParams, DistinguishedName, DnType, SerialNumber,
            PKCS_ECDSA_P256_SHA256,
        };

        let mut params = CertificateParams::default();
        params.alg = &PKCS_ECDSA_P256_SHA256;
        params.serial_number = Some(SerialNumber::from(0x1234u64));
        params.distinguished_name = DistinguishedName::new();
        params.distinguished_name.push(DnType::CommonName, "clean");
        let cert = Certificate::from_params(params).expect("rcgen build");
        let der = cert.serialize_der().expect("rcgen serialize");
        let (_, parsed) = X509Certificate::from_der(&der).expect("x509 parse");

        let mut entries = serde_json::Map::new();
        entries.insert(
            "deadbeef".to_string(),
            serde_json::json!({"reason": "KEY_COMPROMISE"}),
        );

        assert_eq!(
            lookup_revocation(std::slice::from_ref(&parsed), &entries),
            None
        );
    }

    // These locally generated test CAs are injected only into this private helper;
    // production entry points always use the embedded public trust anchors.
    struct Fixture {
        private: String,
        certs: Vec<String>,
        anchors: Vec<(KeyboxRootType, Vec<u8>)>,
    }

    impl Fixture {
        fn new(expired_intermediate: bool) -> Self {
            use rcgen::{
                BasicConstraints, Certificate, CertificateParams, DnType, IsCa, SerialNumber,
            };
            let make_cert = |name: &str, serial, ca, expired| {
                let mut params = CertificateParams::default();
                params.distinguished_name.push(DnType::CommonName, name);
                params.serial_number = Some(SerialNumber::from(serial));
                if ca {
                    params.is_ca = IsCa::Ca(BasicConstraints::Unconstrained);
                }
                if expired {
                    params.not_before = rcgen::date_time_ymd(2000, 1, 1);
                    params.not_after = rcgen::date_time_ymd(2001, 1, 1);
                }
                Certificate::from_params(params).unwrap()
            };
            let root = make_cert("test-root", 1u64, true, false);
            let issuer = make_cert("test-issuer", 2u64, true, expired_intermediate);
            let leaf = make_cert("test-leaf", 3u64, false, false);
            let root_pem = root.serialize_pem().unwrap();
            let root_der = decode_pem_body(&root_pem).unwrap();
            let (_, parsed_root) = X509Certificate::from_der(&root_der).unwrap();
            let anchor = parsed_root.public_key().raw.to_vec();
            Self {
                private: leaf.serialize_private_key_pem(),
                certs: vec![
                    leaf.serialize_pem_with_signer(&issuer).unwrap(),
                    issuer.serialize_pem_with_signer(&root).unwrap(),
                    root_pem,
                ],
                anchors: vec![(KeyboxRootType::AospEc, anchor)],
            }
        }

        fn key_xml(&self) -> String {
            let certificates = self
                .certs
                .iter()
                .map(|pem| format!("<Certificate format=\"pem\">{pem}</Certificate>"))
                .collect::<String>();
            format!(
                "<Key algorithm=\"ecdsa\"><PrivateKey format=\"pem\">{}</PrivateKey>\
                <CertificateChain><NumberOfCertificates>3</NumberOfCertificates>{certificates}\
                </CertificateChain></Key>",
                self.private
            )
        }

        fn report(&self, xml: &str, revoked: &[&str]) -> ValidationReport {
            let entries: serde_json::Map<String, serde_json::Value> = revoked
                .iter()
                .map(|serial| {
                    (
                        serial.to_string(),
                        serde_json::json!({"reason": "KEY_COMPROMISE"}),
                    )
                })
                .collect();
            validate_with_anchors(
                xml.as_bytes(),
                Revocation {
                    source: RevocationSource::Embedded,
                    online_error: None,
                    data: serde_json::json!({"entries": entries}),
                },
                &self.anchors,
            )
            .unwrap()
        }
    }

    fn document(keys: &str) -> String {
        format!(
            "<?xml version=\"1.0\"?><AndroidAttestation>\
            <NumberOfKeyboxes>1</NumberOfKeyboxes><Keybox DeviceID=\"local-test\">\
            {keys}</Keybox></AndroidAttestation>"
        )
    }

    #[test]
    fn complete_local_chain_and_key_pass() {
        let fixture = Fixture::new(false);
        let xml = document(&fixture.key_xml());
        let report = fixture.report(&xml, &[]);
        assert!(report.ok, "{}", report.failure_summary());
        assert!(report.leaf_days_left.is_some());
        assert_eq!(report.keys[0].key_match, KeyMatch::Matched);
        // The test CA must remain untrusted by the production entry point.
        assert!(!validate_full_offline(xml.as_bytes()).unwrap().ok);
    }

    #[test]
    fn revoked_leaf_intermediate_and_root_each_reject_document() {
        let fixture = Fixture::new(false);
        let xml = document(&fixture.key_xml());
        for serial in ["3", "2", "1"] {
            let report = fixture.report(&xml, &[serial]);
            assert!(!report.ok, "revoked serial {serial} accepted");
            assert_eq!(report.keys[0].revocation_serial.as_deref(), Some(serial));
            assert!(report.failure_summary().contains("KEY_COMPROMISE"));
            assert!(report.leaf_days_left.is_none());
            assert!(report.expires_soon);
        }
    }

    #[test]
    fn missing_empty_and_mismatched_private_keys_reject() {
        let fixture = Fixture::new(false);
        let key = fixture.key_xml();
        for invalid in [
            key.replace(&fixture.private, ""),
            key.replace(
                &format!(
                    "<PrivateKey format=\"pem\">{}</PrivateKey>",
                    fixture.private
                ),
                "",
            ),
            key.replace(&fixture.private, &Fixture::new(false).private),
        ] {
            let report = fixture.report(&document(&invalid), &[]);
            assert!(!report.ok);
            assert!(!report.keys[0].errors.is_empty());
        }
    }

    #[test]
    fn good_key_does_not_mask_a_broken_sibling_or_box() {
        let fixture = Fixture::new(false);
        let good = fixture.key_xml();
        let bad = good.replace(&fixture.private, "");
        assert!(!fixture.report(&document(&format!("{good}{bad}")), &[]).ok);
        let two_boxes = document(&good)
            .replace(
                "</AndroidAttestation>",
                &format!("<Keybox>{bad}</Keybox></AndroidAttestation>"),
            )
            .replace("<NumberOfKeyboxes>1", "<NumberOfKeyboxes>2");
        assert!(!fixture.report(&two_boxes, &[]).ok);
        let empty_box = document(&good)
            .replace("</AndroidAttestation>", "<Keybox/></AndroidAttestation>")
            .replace("<NumberOfKeyboxes>1", "<NumberOfKeyboxes>2");
        let report = fixture.report(&empty_box, &[]);
        assert!(!report.ok);
        assert!(report.failure_summary().contains("Keybox#2 has no Key"));
    }

    #[test]
    fn missing_wrong_and_malformed_declared_counts_reject() {
        let fixture = Fixture::new(false);
        let xml = document(&fixture.key_xml());
        for invalid in [
            xml.replace("<NumberOfKeyboxes>1</NumberOfKeyboxes>", ""),
            xml.replace("<NumberOfCertificates>3</NumberOfCertificates>", ""),
            xml.replace("<NumberOfKeyboxes>1", "<NumberOfKeyboxes>2"),
            xml.replace("<NumberOfKeyboxes>1", "<NumberOfKeyboxes>garbage"),
            xml.replace("<NumberOfCertificates>3", "<NumberOfCertificates>2"),
            xml.replace("<NumberOfCertificates>3", "<NumberOfCertificates>garbage"),
        ] {
            let report = fixture.report(&invalid, &[]);
            assert!(!report.ok);
            assert!(report.failure_summary().contains("NumberOf"));
        }
    }

    #[test]
    fn invalid_certificate_nodes_are_not_silently_filtered() {
        let fixture = Fixture::new(false);
        let xml = document(&fixture.key_xml());
        for extra in [
            "<Certificate format=\"der\">invalid</Certificate>",
            "<Certificate format=\"pem\"></Certificate>",
        ] {
            let invalid = xml.replace(
                "</CertificateChain>",
                &format!("{extra}</CertificateChain>"),
            );
            let report = fixture.report(&invalid, &[]);
            assert!(!report.ok);
            assert!(report.failure_summary().contains("certificate #4"));
        }
    }

    #[test]
    fn certificate_with_trailing_der_data_rejects() {
        let mut fixture = Fixture::new(false);
        let mut der = decode_pem_body(&fixture.certs[0]).unwrap();
        der.extend_from_slice(b"trailing");
        let body = base64::engine::general_purpose::STANDARD.encode(der);
        fixture.certs[0] =
            format!("-----BEGIN CERTIFICATE-----\n{body}\n-----END CERTIFICATE-----");
        let report = fixture.report(&document(&fixture.key_xml()), &[]);
        assert!(!report.ok);
        assert!(report.failure_summary().contains("trailing DER data"));
    }

    #[test]
    fn expired_intermediate_rejects_even_when_leaf_is_current() {
        let fixture = Fixture::new(true);
        let report = fixture.report(&document(&fixture.key_xml()), &[]);
        assert!(!report.ok);
        assert!(report.keys[0].chain_valid);
        assert!(report
            .failure_summary()
            .contains("certificate #2 is outside"));
    }

    #[test]
    fn algorithm_must_match_leaf() {
        let fixture = Fixture::new(false);
        for algorithm in ["rsa", "unknown", ""] {
            let xml = document(
                &fixture
                    .key_xml()
                    .replace("algorithm=\"ecdsa\"", &format!("algorithm=\"{algorithm}\"")),
            );
            assert!(!fixture.report(&xml, &[]).ok);
        }
    }

    #[test]
    fn pem_requires_matching_footer_and_single_block() {
        for pem in [
            "-----BEGIN CERTIFICATE-----\nAAEC",
            "-----BEGIN CERTIFICATE-----\nAAEC\n-----END PUBLIC KEY-----",
            "-----BEGIN CERTIFICATE-----\nAAEC\n-----END CERTIFICATE-----\njunk",
        ] {
            assert!(decode_pem_body(pem).is_err());
        }
    }

    #[test]
    fn malformed_xml_preserves_specific_diagnostics() {
        for xml in [
            "<WrongRoot/>",
            "<AndroidAttestation>",
            "<AndroidAttestation/><AndroidAttestation/>",
            "<!DOCTYPE AndroidAttestation><AndroidAttestation/>",
            "text<AndroidAttestation/>",
        ] {
            assert!(validate_full_offline(xml.as_bytes()).is_err());
        }
        let error = validate_full_offline(b"<AndroidAttestation><Keybox></AndroidAttestation>")
            .unwrap_err()
            .to_string();
        assert!(error.contains("keybox XML parse failed:"));
        assert!(error.len() > "keybox XML parse failed:".len());
    }

    #[test]
    fn xml_whitespace_comments_and_cdata_are_supported() {
        let fixture = Fixture::new(false);
        let xml = document(&fixture.key_xml())
            .replace(
                &fixture.private,
                &format!("<![CDATA[{}]]>", fixture.private),
            )
            .replace("<Keybox ", "<!-- local fixture -->\n<Keybox ");
        let report = fixture.report(&xml, &[]);
        assert!(report.ok, "{}", report.failure_summary());
    }

    #[test]
    fn sec1_ec_private_key_remains_supported() {
        use p256::pkcs8::DecodePrivateKey;
        let mut fixture = Fixture::new(false);
        let key = p256::SecretKey::from_pkcs8_pem(&fixture.private).unwrap();
        fixture.private = key
            .to_sec1_pem(p256::pkcs8::LineEnding::LF)
            .unwrap()
            .to_string();
        let report = fixture.report(&document(&fixture.key_xml()), &[]);
        assert!(report.ok, "{}", report.failure_summary());
    }
}
