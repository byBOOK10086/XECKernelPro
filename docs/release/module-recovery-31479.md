# Module / keybox fixes in 31479

Diagnosis and repairs for the four user-reported problems (2026-12-21).

## 1. Module flash failures

- **N-24 (recovery regression)** — `install_lock::ancestor_is_holder` treated the
  current process as its own ancestor. `recover_install_guards()` runs *after*
  `lock_install_mutations()` has taken the flock, so it always saw "self holds
  the lock" and returned early: interrupted install journals were never
  recovered, and a single crash left the module permanently unable to reinstall
  (`unresolved install journal; recover before retry`). Fixed by walking only
  strict ancestors (parent → …), and the pure helpers now live in
  `userspace/ksud/src/install_lock.rs` so the host test suite actually runs
  them (3 tests).
- **Per-install TMPDIR** — nested installs (module packs calling
  `ksud module install` inside `customize.sh`) shared `/dev/tmp`; the inner
  installer's `rm -rf "$TMPDIR"` deleted the outer staging tree. Each install
  now gets `KSU_INSTALL_TMPDIR` under the working dir and `BOOTMODE=true`.
- **Manager flash screen** — `FlashEffect` now catches any exception, writes it
  to the on-screen log and lands on FAILED instead of hanging at "刷写中".

## 2. Modules installed but not effective

- **safe-mode prop misread** — `utils::is_safe_mode()` read
  `persist.sys.safemode` / `ro.sys.safemode`; a stale `1` made post-fs-data call
  `disable_all_modules()` and skip every stage. XEC's kernel hard-disables safe
  mode by policy, so only `ksucalls::check_kernel_safemode()` is consulted now
  (mount state returns false).
- **leftover Magisk traces** — the "Magisk detected → skip post-fs-data /
  service / boot-completed" gates fired from a pure file probe, so a device
  migrated from Magisk never ran any module script. New
  `foreign_magisk_owns_modules()` restricts those gates to mount state; kernel
  state logs and ignores the leftovers.
- **magic mount hoist** — `system/vendor` etc. were only hoisted when
  `canonicalize(/vendor) == canonicalize(/system/vendor)`. On GKI
  `/system/vendor` usually does not exist, so vendor/product/system_ext/odm
  files were mounted at non-existent paths. Hoist now follows Magisk's rule
  (`/<part>` is a directory).
- **metamodule without mount capability** — a disabled metamodule (e.g. NoMount
  after its bootloop guard trips) or one without `metamount.sh` made
  `mount_modules()` a silent no-op: no metamodule mount and no magic mount.
  New `metamodule::active_mount_provider()` falls back to the built-in magic
  mount.
- **per-module activation isolation** — one broken activation journal no longer
  aborts activating the other pending modules.

## 3. Modules that cannot be uninstalled

- Uninstall of a module that only exists in `/data/adb/modules_update`
  (installed but not rebooted, or left over from an interrupted flash) now
  removes the pending tree instead of failing with "Module not found";
  `undo-uninstall` also clears a pending `remove` marker.
- `.activation` backups are no longer resurrected after uninstall: recovery is
  three-state (live exists → drop stale backup; live missing + staged exists →
  restore; live missing + no staged → drop), and uninstall/prune delete the
  module's backup.
- `.gc-*` tombstones are cleaned first and journal recovery continues per
  module, so one bad journal cannot block all the others.
- The `remove` marker is created with create-new/no-follow semantics instead of
  `File::create` (which would follow a symlink planted by a module).

## 4. "All signing keys are revoked"

- **UI text collapsed every apply failure into "可能已吊销"**: the manager maps
  any `carrier:set-custom` failure to `keybox_web_failed_verify`
  ("箱子未通过引擎校验（可能已吊销或格式不受支持）"). Expired, chain/private
  key mismatch, write failure and real revocation all looked the same.
- **Mirror feed mixed an expired box with the fallback**: `/d/keybox/xec` used
  to contain Yurikey72 (leaf 2026-12-01, expired) + Yurikey58. The engine's
  validator requires *every* key in the document to be valid
  (`ok = errors.is_empty() && keys.all(ok)`), so the whole document failed and
  OMK derivation rejects multi-box documents. `keybox_mirror.py` now drops any
  box whose leaf expires within 7 days; the rebuilt feed is a single valid
  Yurikey58 box (12 601 B XML, 16 804 B feed) and was uploaded + verified.
- **Revocation itself is not checked locally**: `KeyboxPoolRepository.validate()`
  checks structure/private-key/chain/dates/root but never CRL/OCSP/status, and
  the engine's offline `status.json` only holds ≤32-digit serials while
  Yurikey58's leaf serial is 39 digits
  (`134078943617139521927251692639770420338`), so `keybox health` cannot see a
  revocation. A real Google status check (or a complete status snapshot) is
  still required; if Yurikey58 is on Google's current list it must be replaced
  with a fresh box.
