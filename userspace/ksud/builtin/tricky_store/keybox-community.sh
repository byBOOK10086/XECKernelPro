#!/system/bin/sh
# XECKernel Pro community keybox fallback.
#
# Fetches the community-maintained keybox catalog that Integrity-Box also uses
# (catalog + shuffled-base64 payloads), decodes one fresh RKP keybox, validates
# it with ta-enhanced and writes it to <outdir>/keybox.xml.
#
# Why: our own mirror can be stale or unreachable while upstream keeps rotating
# keyboxes; without a usable box the TEE engine keeps detector routing off and
# Maple/Play-Integrity style checks see the real unlocked TEE. This fallback is
# only consulted when every configured mirror feed failed.
#
# The catalog format and the shuffled alphabet are observations of the public
# Integrity-Box "Spectre" source (GPL-3.0); this implementation is independent.
#
# Usage: keybox-community.sh <outdir>
# Prints: "ok <days_left> <root> <source> <version>" on success.
# Exit: 0 ok, 2 catalog, 3 candidate, 4 payload/decode, 5 validate, 6 install.
set -u

OUT=${1:-}
[ -n "$OUT" ] || { echo "usage: $0 <outdir>" >&2; exit 2; }
mkdir -p "$OUT" 2>/dev/null || exit 2

CATALOG_URL=${KEYBOX_COMMUNITY_CATALOG:-https://rawbin.dpejoh.com/catalog}
KEY_BASE=${KEYBOX_COMMUNITY_BASE:-https://rawbin.dpejoh.com/key}
MIN_DAYS=${KEYBOX_COMMUNITY_MIN_DAYS:-2}
MAX_TRIES=${KEYBOX_COMMUNITY_MAX_TRIES:-4}
STD='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
SHUF='1dgWnocayqxU3r6vA5lCIPYfHmkV08b4tz+KMsp2NQ9LRXihODwSj7BEFJ/ZuGTe'

log() { printf '%s\n' "$*" >&2; }

_fetch() {
    # $1=url $2=out
    rm -f "$2"
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL --proto '=https' --proto-redir '=https' --connect-timeout 8 \
            --max-time 30 --max-filesize 2097152 -o "$2" "$1" 2>/dev/null && return 0
    fi
    for bb in /data/adb/ksu/bin/busybox /data/adb/xecpro/bin/busybox /data/adb/magisk/busybox; do
        [ -x "$bb" ] || continue
        "$bb" wget -q -T 8 -t 2 -O "$2" "$1" 2>/dev/null && [ -s "$2" ] && return 0
    done
    command -v wget >/dev/null 2>&1 && wget -q --timeout=8 --tries=2 -O "$2" "$1" 2>/dev/null
}

_decode() {
    # $1=payload $2=out; shuffled base64 -> standard -> raw XML
    tr "$SHUF" "$STD" < "$1" > "$2.b64" 2>/dev/null || return 1
    if command -v base64 >/dev/null 2>&1; then
        base64 -d "$2.b64" > "$2" 2>/dev/null && return 0
    fi
    for bb in /data/adb/ksu/bin/busybox /data/adb/xecpro/bin/busybox /data/adb/magisk/busybox; do
        [ -x "$bb" ] || continue
        "$bb" base64 -d "$2.b64" > "$2" 2>/dev/null && return 0
    done
    return 1
}

_ta_bin() {
    for b in /data/adb/ksu/builtin/TA_enhanced/bin/arm64-v8a/ta-enhanced \
             /data/adb/ksu/builtin/TA_enhanced/bin/ta-enhanced \
             /data/adb/.xudc_secure/ta-enhanced/bin/ta-enhanced \
             /data/adb/tricky_store/ta-enhanced/bin/ta-enhanced \
             /data/adb/modules/TA_enhanced/bin/arm64-v8a/ta-enhanced; do
        [ -x "$b" ] && { printf '%s\n' "$b"; return 0; }
    done
    return 1
}

_field() {
    # $1=entry line $2=key; prints the JSON string/number
    printf '%s' "$1" | sed -n 's/.*"'"$2"'":"\([^"]*\)".*/\1/p'
}

WORK="$OUT/.work.$$"
mkdir -p "$WORK" 2>/dev/null || exit 2
trap 'rm -rf "$WORK"' EXIT HUP INT TERM

CATALOG="$WORK/catalog.json"
log "fetching catalog"
_fetch "$CATALOG_URL" "$CATALOG" || { log "catalog download failed"; exit 2; }
[ -s "$CATALOG" ] || { log "empty catalog"; exit 2; }

# The catalog is a single-line JSON document; split entries without jq.
tr -d '\r\n' < "$CATALOG" | sed 's/},{/}\n{/g' > "$WORK/entries" 2>/dev/null || exit 3
[ -s "$WORK/entries" ] || { log "unparsable catalog"; exit 3; }

TA=$(_ta_bin) || { log "ta-enhanced not staged"; exit 5; }

tries=0
# Newest first: the catalog lists fresh entries before old ones; accept the
# first entry that is not revoked/softbanned, is RKP, lies in the future and
# passes ta-enhanced validation with enough days left. Only entries we actually
# download count against MAX_TRIES, so a run of skipped legacy entries cannot
# exhaust the budget before the first real attempt.
while IFS= read -r entry; do
    case "$entry" in *'"revoked":true'*) continue ;; esac
    case "$entry" in *'"softbanned":true'*) continue ;; esac
    case "$entry" in *'"rkp":true'*) : ;; *) continue ;; esac
    source=$(_field "$entry" source)
    version=$(_field "$entry" version)
    [ -n "$source" ] && [ -n "$version" ] || continue
    tries=$((tries + 1))
    [ "$tries" -le "$MAX_TRIES" ] || break
    payload="$WORK/payload"
    xml="$WORK/keybox.xml"
    rm -f "$payload" "$xml" "$xml.b64"
    log "trying $source/$version"
    _fetch "$KEY_BASE/$source/$version" "$payload" || { log "payload download failed"; continue; }
    [ -s "$payload" ] || { log "empty payload"; continue; }
    _decode "$payload" "$xml" || { log "decode failed"; continue; }
    grep -q '<AndroidAttestation' "$xml" 2>/dev/null || { log "decoded payload is not keybox xml"; continue; }
    report=$("$TA" keybox validate "$xml" 2>/dev/null) || { log "validator failed"; continue; }
    # ta-enhanced >=5.53 prints JSON; accept both compact and spaced forms.
    case "$report" in
        *'"ok": true'*|*'"ok":true'*) : ;;
        *) log "validation rejected"; continue ;;
    esac
    days=$(printf '%s' "$report" | sed -n 's/.*"leaf_days_left": *\(-\{0,1\}[0-9][0-9]*\).*/\1/p' | head -n 1)
    root=$(printf '%s' "$report" | sed -n 's/.*"root_type": *"\([^"]*\)".*/\1/p' | head -n 1)
    case "$days" in ''|*[!0-9-]*) days=-1 ;; esac
    [ "$days" -ge "$MIN_DAYS" ] 2>/dev/null || { log "too few days: $days"; continue; }
    cp -f "$xml" "$OUT/keybox.xml" 2>/dev/null || { log "install failed"; exit 6; }
    chmod 644 "$OUT/keybox.xml" 2>/dev/null
    printf 'ok %s %s %s %s\n' "$days" "${root:-unknown}" "$source" "$version"
    exit 0
done < "$WORK/entries"

log "no usable community keybox"
exit 3
