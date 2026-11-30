# Partition and file protection

The feature is disabled by default. It protects the currently installed content, including existing modifications; it does not restore a factory image or create a snapshot.

## Control and scope

- The manager saves the requested enabled state before it enables the kernel policy through its authenticated JNI driver descriptor.
- Disabling uses that descriptor first; only after the kernel has disabled the policy does userspace save the disabled state. Both the dedicated ioctl and the generic feature channel reject a non-manager attempt to disable protection.
- The default mask selects all defined classes plus ALL_RAW and FILES (`0x7fff`). Raw discovery includes by-name and device-mapper aliases. Writes to their parent whole-disk devices are blocked; unrelated disks remain outside that parent rule.
- File protection resolves the live superblocks for selected block devices and important mount roots, including `/data`, `/system`, `/vendor`, `/dev`, `/product`, `/system_ext`, `/odm` and `/metadata`. Existing overlays remain in place. Protection follows filesystem/inode identity rather than a filename prefix.
- It denies regular-file writes (including existing file descriptors), directory mutation permissions, truncation/attribute/xattr changes, shared writable file mappings, regular-file/directory ioctls, and replacement/removal of protected mounts. Normal character-device payload I/O remains available so Binder and input devices can operate; changing their filesystem entries is denied.
- Unknown ioctls on protected block devices are denied; only explicitly listed read-only geometry/status queries are allowed.

Freezing `/data` means normal Android and application persistence is also denied. The UI must state this before enabling. This mode is unsuitable for ordinary continued phone use. The kernel refuses activation when existing shared writable mappings prevent safe enforcement, or discovery/hook installation cannot finish. A failed activation is reported as a failure, not as an enabled feature.

## Boot rescue

An independent Linux input handler observes volume-down without consuming or modifying key events. During the first 120 seconds after registration and before boot completion, holding volume-down continuously for two seconds latches a bypass for this boot. Short presses and the two-volume-key combination do not trigger it. The existing physical safe-mode mechanism can also bypass the policy.

The bypass is handled in a workqueue and clears the running protection without replacing the saved user preference. It covers only the period after the LKM and input driver are running. A bootloader logo, bootloader Fastboot, recovery using another kernel and offline flashing are outside this LKM. No bootloader key combination or configuration is changed.

## Logging and limits

Enable/disable results, denied operations and the physical bypass are placed in the bounded kernel event queue independently of the optional root-command logging switch. Records include task identity, operation and filesystem/device identity. Queue capacity is finite and dropped-event counts are preserved by the queue. Data is not promised to persist on a frozen `/data`; kernel messages or queued events may be lost on reboot.

This is an access-denial policy, not a byte-exact disk snapshot. It does not revoke arbitrary code already executing in the kernel, control another kernel/bootloader, or guarantee that previously queued kernel I/O and every vendor-specific character-device passthrough have been stopped. Enabling concurrently with in-flight VFS/mmap operations requires device validation; the current mapping scan is not a substitute for that validation. Do not claim universal anti-brick behavior or complete immutable storage based on compilation alone.

## Validation

`python scripts/test_kernel_regressions.py` executes the actual selected kernel functions with host stubs. Partition cases cover allocation failure cleanup, filesystem activation failure, parent-disk scope, manager-only disabling, safe-mode latching, file/device permissions, and two-second input behavior. They do not test an Android VFS or real flash media.

`tests/kernel/partition_guard_uapi_test.c` checks the 72-byte ABI and mask layout. The standalone LKM workflow compiles the supported eight KMI variants. A complete Android build, true device enable/disable, preserved mappings, reboot replay and physical rescue must be assessed separately.
