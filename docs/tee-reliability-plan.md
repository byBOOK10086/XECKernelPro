# TEE integration reliability

Scope: conservative observation, authenticated updates, user ownership, serialized
file replacement and explicit rollback limits. No release until validation.

1. Use one tri-state injection probe in the manager, watchdog and diagnostics.
2. Require a validator, complete successful validation, and either HTTPS or the
   explicit domestic-mirror HTTP allowlist for every feed. The upstream GitHub
   feed is not contacted at all.
3. Preserve custom files regardless of health; unknown ownership is never automatic.
4. Serialize update and mirror writes, retain backups and report file-level outcomes.
5. Test observation failures, invalid candidates, fallback, ownership, lock contention
   and interruption recovery; build the manager.
6. Assess upstream 1.3.0 artifacts and integration compatibility. Add read-only OnePlus
   service diagnostics with explicit unknown states and recovery guidance.

There is still no HTTPS feed. Since 2026-11-29 plain HTTP is accepted **only** for
the project's own domestic mirror host (`42.193.123.248`, overridable with
`XEC_KEYBOX_HTTP_HOSTS`); every other plain-HTTP URL is skipped. Setting
`XEC_KEYBOX_FEEDS=""` disables network refresh completely while leaving local
pool selection active (reported as `blocked-no-allowed-source`). No private
keys, hardware secure storage, RPMB provisioning, SOTER enrollment or generated crypto
configuration are reset. File rollback cannot restore application keys retired by
the upstream engine.

## Release decision (2026-11-22)

The user asked to ship this branch as 31450. Adopted the read-only vendor
diagnostics from the smaller carrier branch verbatim; kept this branch's
OMY 1.3.0 payload and serialized HTTPS-only feed. Automatic keybox replacement
stayed off because no HTTPS feed was configured, so it reported
`blocked-no-https-source` instead of downloading anything.

Still unverified: no physical-device run of the new keystore2 injection path.
The built-in box expires 2026-11-25; a follow-up build with a fresh keybox is
required as soon as upstream rotates.

## Keybox freshness gate (2026-11-25, rewritten 2026-11-29)

The 2026-11-25 expiry was hit on a real device before a follow-up build existed.
The carrier's detector routing (`engineconf.sh`) refuses to inject an expired
chain, so detector packages were stripped from `target.txt` and received the
real TEE attestation. The boot-state spoof still claimed a locked/verified
device, so Maple 2.8.2 reported four hard contradictions on 31452:
"证明与启动命令行不符", "TEE验证状态异常", "TEE启动状态侧信道" and
"引导锁状态分级". After installing a current keybox the same scan reported
293/293 perfect checks.

The 2026-11-29 upstream generation (Yurikey72) has a leaf valid only
2026-11-19..2026-12-01, and upstream had not published a successor. Requiring a
fresh *short-lived* box would therefore have blocked 31455 and forced shipping
the already-expired one. The carrier now ships a **pool** instead.

### What the gate enforces (build fails)

`scripts/check_keybox_freshness.py` runs in the CI guards job with no arguments
and checks both `userspace/ksud/builtin/tricky_store/keybox.xml` and
`manager/app/src/main/assets/xec_keybox.xml`:

1. Both documents parse, declare the right `<NumberOfKeyboxes>`, and every box
   is structurally sound: 2..8 certificates, issuer/subject links, certificate
   signatures verify, leaf key matches `<PrivateKey>`, root is self-signed.
2. No certificate serial appears in `keybox-denylist.txt`. Revocation is a hard
   error even if another box is usable: Maple 3.0.0 compares every serial in the
   injected chain against Google's revocation list (`att_a06_revocation` /
   `attestation_revocation`), and a revoked box is worse than an expired one.
3. At least one box is **usable right now** in each document: every certificate
   in its chain inside its validity window, Google / Google-RKP root, an ECDSA
   key (OMY refuses a keybox with no EC entry), leaf at least `--require-days`
   left (default 1.0, same floor as the runtime selector). This is the
   incident-prevention rule: no release with NO usable box.
4. The engine carrier's pool **ends with a usable box**. OMY resolves EC and RSA
   independently and keeps the *last* block of each, so the last box is what
   signs when the selector never runs. It must also carry every algorithm used
   earlier in the pool; otherwise OMY would pair two different keybox identities.

### Warnings, not failures (rotation in progress)

* The best usable box has less than `--min-days` head-room (default 3.0 days).
  31455 ships a primary with ~1 day left because upstream had not rotated; the
  bundled long-lived fallback (Yurikey58, leaf 2030, root 2034) plus the mirror
  refresh cover the gap.
* Some box is already expired / not yet valid. Expected for the rotating primary
  once it ages out; the selector simply stops choosing it.

Current result on 2026-11-29 (also verified with `--as-of 2026-12-02`):

```
box[0] alg=ecdsa       root=google_rkp leaf_days_left=1    valid_now=True
box[1] alg=ecdsa,rsa   root=google     leaf_days_left=1397 valid_now=True
best usable box[1] leaf_days_left=1397 root=google
WARN: primary (first) box[0] has 1 day(s) left (< 3.0)
Bundled keybox is usable; 2 warning(s) above (rotation pending).
```

The gate exits 0, so a 31455 build is not blocked. `--as-of YYYY-MM-DD` evaluates
UTC noon of that day and is how the expiry scenario is rehearsed offline.

## Runtime self-healing (2026-11-29)

The carrier (`userspace/ksud/builtin/tricky_store/`) owns three pieces:

* **Pool.** `keybox.xml` is an `AndroidAttestation` with two `<Keybox>` elements:
  first the current upstream box (short-lived, Google-RKP), last the long-lived
  Yurikey58 box (Google root, leaf 2030-09-26, not on the Maple revocation
  snapshot). The manager APK asset `xec_keybox.xml` is byte-identical and is what
  the manager keybox pool lists offline.
* **Selector.** `service.sh` sources `keybox_feed.sh` and, before routing
  detectors, runs `select_keybox_from_pool`: split the pool, validate each box
  with `ta-enhanced keybox validate`, reject denylisted serials, pick the first
  usable box (primary while valid, long-lived fallback once it is not), and
  atomically replace the single-box live copy `$RUNTIME/keybox.xml`, then mirror
  it to `/data/misc/keystore/omk`. A fast path (offline `keybox health` at least
  1 day left, same sha, same pool) keeps the boot path cheap. Selections and
  outcomes are recorded in `.keybox_selected` (sha/days/root/role only - never
  key material) and logged.
* **Feed refresh.** `refresh_keybox_if_stale` downloads from the domestic mirror
  (`http://42.193.123.248:5244/d/keybox/xec` and `/d/keybox/yurikey`), accepts
  plain XML or base64, applies the same full validation plus the denylist and a
  `KEYBOX_FEED_MIN_DAYS` head-room floor, and replaces the live file through the
  usual flock + backup + pending transaction. A mirror that still carries the
  revoked Yurikey54 box is rejected by the denylist even though ta-enhanced's own
  validator (which does not know that list) would accept it.

Ownership rules are unchanged: `.keybox-user-managed`, or a live file that is
neither the shipped copy, our last selected box, nor the current pool, is never
touched. The manager's own `keybox set-custom` path also writes
`.keybox-user-managed`.

### What happens on 2026-12-01

The primary leaf expires 2026-12-01 02:19 UTC. From that moment
`ta-enhanced keybox validate` reports it unusable:

* the selector (at boot before routing, and on the periodic sweep) installs the
  long-lived fallback and mirrors it, so `keybox health` reports
  `1 ~1394 google` and detector routing stays `on`;
* the periodic loop re-runs routing immediately after a keybox change instead of
  waiting for the 5-minute cadence, so there is no routing window on the stale box;
* if the selector cannot run at all (ta-enhanced not staged yet), the live file
  is still the two-box pool and OMY's last-block rule signs with the fallback,
  which the release gate guarantees is usable; `_route_decision` also keeps
  injecting when health is unavailable (`on no-health`);
* `off` remains only for the honest "no usable box at all" case (for example a
  user-managed box that expired, or a build old enough that the fallback expired
  too), and that is exactly what the gate now prevents from shipping.

## Refresh procedure

1. Run `_scratch/keybox_mirror.py fetch` (daily mirror) and confirm upstream has
   a newer generation.
2. Decode `_scratch/keybox-mirror/yurikey` into the first box of
   `userspace/ksud/builtin/tricky_store/keybox.xml`; keep the long-lived,
   unrevoked box as the last box. If a box enters Google's revocation list, add
   its leaf serial to `keybox-denylist.txt` first.
3. Copy the merged document byte-for-byte to
   `manager/app/src/main/assets/xec_keybox.xml` (the release verifier asserts the
   APK asset equals this file).
4. Rebuild/upload `/keybox/xec` on the domestic mirror from the same merged
   document (`_scratch/keybox_mirror.py build upload verify`), then rerun the
   gate locally before pushing the release commit. **Before running `build`,
   point that script's `LEGACY_SRC` at the safe Yurikey58 box** - its historical
   source was the revoked Yurikey54, and an `upload` from the stale script would
   re-publish the revoked pool.
5. Do not bump `versionCode` for a release while the gate is red.

## Residual risks (2026-11-29)

* No physical device was available this round: the selector, transaction and
  routing changes are validated by the offline simulation only.
* The bundled revocation snapshot is Maple 3.0.0's 2026-10-16 list. A box
  revoked after that date is only caught by the online lookup in
  `ta-enhanced keybox validate` (best effort) or by a later denylist update.
* The manager's Kotlin keybox pool validates chains but not revocation. Fixed
  bundled/mirror feeds avoid offering a revoked box; a box already applied by an
  older build stays user-managed by policy.
* `post-fs-data.sh` seeds OMY before the selector runs. On a boot that starts
  with an already-expired live box, OMY can serve that expired chain for the few
  seconds until `service.sh` selects the fallback. It never receives the real TEE
  in that window, and routing is computed only after selection.
