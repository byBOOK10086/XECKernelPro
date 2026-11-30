# Partition and file protection

The feature is disabled by default. It protects the currently installed content, including existing modifications; it does not restore a factory image or create a snapshot.

## Control and scope

- The manager saves the requested enabled state before it enables the kernel policy through its authenticated JNI driver descriptor.
- Disabling uses that descriptor first; only after the kernel has disabled the policy does userspace save the disabled state. Both the dedicated ioctl and the generic feature channel reject a non-manager attempt to disable protection.
- The default mask selects all defined classes plus ALL_RAW and FILES (`0x7fff`). Raw discovery includes by-name and device-mapper aliases. Resolved devices are held through open read-only block files; restoration uses those same objects even if an alias changes. Every discovered selected alias must resolve or activation fails. Writes to their parent whole-disk devices are blocked; unrelated disks remain outside that parent rule.
- File protection resolves the live superblocks for selected block devices and important mount roots, including `/data`, `/system`, `/vendor`, `/product`, `/system_ext`, `/odm` and `/metadata`. The `/dev` superblock is excluded, including bind aliases: its live property/shared-memory files remain writable; block-device aliases under it retain raw-device protection. Existing overlays remain in place. Protection follows filesystem/inode identity rather than a filename prefix.
- It denies regular-file writes (including existing file descriptors), directory mutation permissions, truncation/attribute/xattr changes, shared writable file mappings, regular-file/directory ioctls, and replacement/removal of protected mounts. Normal character-device payload I/O remains available so Binder and input devices can operate; changing entries on protected filesystems is denied. Device-node entries in the excluded devtmpfs remain mutable.
- Native ioctls and, on kernels with a separate LSM entry, 32-bit compat ioctls use the same policy. Unknown ioctls on protected block devices are denied; only explicitly listed read-only geometry/status queries are allowed.

Freezing `/data` means normal Android and application persistence is also denied. The UI must state this before enabling. This mode is unsuitable for ordinary continued phone use. The selected scope leaves devtmpfs content mutable because Android init retains shared writable property mappings under `/dev`. This is an explicit scope choice. Files on protected `/data` may also have shared mappings; activation still fails when any such mapping can write, rather than revoking it or pretending it is protected.

The kernel refuses activation when existing shared mappings which can become writable prevent enforcement, or discovery/hook installation cannot finish. Atomic `mapping_deny_writable` references are held for existing regular-file and raw-device mappings, including the parent disk, until rollback or disabling. This closes the gap between the LSM mmap check and mapping installation for those mappings. A failed activation is reported as a failure, not as an enabled feature.

Boot replay activates at the end of post-fs-data, after module scripts and mounts. Changes made by those startup scripts precede the protected state. Root remains trusted to edit the saved next-boot intent while storage is writable; manager-only disabling refers to the running policy. Root can replay enabling only before boot completion; later runtime enabling also requires the manager.

## Boot rescue

An independent Linux input handler observes volume-down without consuming or modifying key events. During the first 120 seconds after registration and before boot completion, holding volume-down continuously for two seconds latches a bypass for this boot. Short presses and the two-volume-key combination do not trigger it. The existing physical safe-mode mechanism can also bypass the policy. Activation fails if the rescue handler could not register or no volume-down input device has connected; this checks availability, not successful physical operation on a particular phone.

The bypass is handled in a workqueue and clears the running protection without replacing the saved user preference. It covers only the period after the LKM and input driver are running. A bootloader logo, bootloader Fastboot, recovery using another kernel and offline flashing are outside this LKM. No bootloader key combination or configuration is changed.

## Logging and limits

Enable/disable results, denied operations and the physical bypass are placed in the bounded kernel event queue independently of the optional root-command logging switch. Records include task identity, operation and filesystem/device identity. Queue capacity is finite and dropped-event counts are preserved by the queue. Data is not promised to persist on a frozen `/data`; kernel messages or queued events may be lost on reboot.

This is an access-denial policy, not a byte-exact disk snapshot. It does not revoke arbitrary code already executing in the kernel, control another kernel/bootloader, or guarantee that previously queued kernel I/O and every vendor-specific character-device passthrough have been stopped. Enabling concurrently with in-flight VFS operations requires device validation. Metadata generated internally by filesystems (including access-time updates), stacked filesystems and vendor paths have not been shown to remain immutable by these LSM checks. Do not claim universal anti-brick behavior or complete immutable storage based on compilation alone.

## Validation

`python scripts/test_kernel_regressions.py` executes the actual selected kernel functions with host stubs. Partition cases cover allocation failure cleanup, filesystem activation failure, parent-disk scope, SET/GET authorization before credential override, safe-mode latching, file/device permissions, correct internal block-inode selection, held-device restoration after aliases change, mapping-reference rollback, version-specific per-device RO flags, and two-second input behavior. They do not test an Android VFS or real flash media.

`tests/kernel/partition_guard_uapi_test.c` checks the real headers for the 72-byte ABI and mask layout; the host regression runner compiles it on Linux. The standalone LKM workflow compiles the supported eight KMI variants. A complete Android build, true device enable/disable, preserved mappings, reboot replay and physical rescue must be assessed separately.
