# KMI module payloads

XECKernel carries these upstream module archives unmodified. Their authors
retain copyright, and the upstream license terms apply.

- **ReZygisk v1.0.0** by The PerformanC Organization and contributors.
  [Release](https://github.com/PerformanC/ReZygisk/releases/tag/v1.0.0) |
  [Corresponding source and build scripts](https://github.com/PerformanC/ReZygisk/tree/333d423cde1a959958d9fce380bd017cf6c1cf64).
  The tagged README declares AGPL-3.0 and links to a root LICENSE containing
  GPLv3. The root license is reproduced in `ReZygisk-LICENSE.txt`; the module
  ZIP carries the upstream AGPL-3.0 text for its WebUI in `webroot/LICENSE`.
- **HMA-OSS oss-177**, Zygisk variant, by frknkrc44 and contributors.
  [Release](https://github.com/frknkrc44/HMA-OSS/releases/tag/oss-177) |
  [Corresponding source and build scripts](https://github.com/frknkrc44/HMA-OSS/tree/0f4618be83c034c3a4935f4c33825c948ce171b3).
  The tagged AGPL-3.0 license is reproduced in `HMA-OSS-AGPL-3.0.txt`.

The source links point to the exact upstream revisions, including any submodule
pins. The XECKernel integration and packaging scripts are available in the
[XECKernelPro repository](https://github.com/byBOOK10086/XECKernelPro).

Installation model: the pinned ZIPs are installed unmodified as standard
modules under `/data/adb/modules/rezygisk` and `/data/adb/modules/hma_oss_zygisk`
by running their own upstream `customize.sh` via ksud's `installer.sh`
(`BOOTMODE=false`). ReZygisk is enabled by default; users can disable, update
or uninstall it from the module page, and removal does not trigger automatic
reinstallation. Standard module SELinux labels are kept as shipped, and upstream
`sepolicy.rule` is normalised at install time for KernelSU-family policy
(type `ksu` mapped to `xecpro`, nonexistent `magisk` rules omitted, and the
minimum supplemental socket/label rules needed by ReZygisk's daemon sockets
under SELinux Enforcing). `/data/adb` stays at mode 0700 so ordinary
applications cannot read module files or directory contents.

License compatibility: XECKernel's own original code is AGPL-3.0-or-later;
ReZygisk's tagged README declares AGPL-3.0 (with GPLv3 LICENSE and webroot
AGPL-3.0), and HMA-OSS is AGPL-3.0. GPLv3 and AGPLv3 are explicitly compatible
under AGPL-3.0 section 13; unmodified upstream archives remain under their
respective upstream terms and copyrights.
