# 历史实发资产与组件清单

2026-12-11 复算公开发布 `v31461-fb0b331f` 的 13 个资产，与 GitHub API 的大小和 SHA-256 逐一匹配。APK、TA ZIP 和 TEE ZIP 共 389 个文件条目，逐路径、解压大小和 SHA-256 见 [SBOM](SBOM.json)。目录记录不计文件。此清单覆盖历史发布。工作树 `artifacts/` 仅含 29 张 PNG、2 张 SVG 和 3 个 Python 脚本。候选包未构建。 [原始资产目录](../../_scratch/next-31455/review-20261211/release-31461)

| 文件 | 字节 | SHA-256 | 包内文件 | 状态 |
| --- | ---: | --- | ---: | --- |
| `XECKernelPro-TA-module.zip` | 3,253,017 | `a079e74f147f5bc057225d76310777aec1cedfabe9484c625323085bf5ae5cf7` | 52 | RELEASE BLOCKER |
| `XECKernelPro-TEE-module.zip` | 4,392,425 | `fed9df0268101b27b1a964aa6319e7cbf8bbc7199593f43735be0163d402f49b` | 22 | RELEASE BLOCKER |
| `XECKernel_Ultra_v31459-2e209b84-13-gfb0b331_31461-release.apk` | 24,876,486 | `b9b82a03d6a28e7ee9728a9c4f416c2ce423da5170cf6b31ebd1321a9627e77e` | 315 | RELEASE BLOCKER |
| `aarch64-android12-5.10_kernelsu.ko` | 670,632 | `b419f56c6abc5217b4aae0387830f6ca3be572f0edada8aea8e4d852d6256c3e` | 单文件 | RELEASE BLOCKER |
| `aarch64-android13-5.10_kernelsu.ko` | 666,944 | `79cf4187d910510b2000e2ac2d37aad9bb77be8be7cf48a9aa5f878f8bf1306b` | 单文件 | RELEASE BLOCKER |
| `aarch64-android13-5.15_kernelsu.ko` | 709,472 | `3b3954ebde6f586307cce507d57dcd1b0095196d9c16a478d622f6850eb7974f` | 单文件 | RELEASE BLOCKER |
| `aarch64-android14-5.15_kernelsu.ko` | 871,336 | `22cb7ab493b40b43b0a9bb0f8e7a9c53a3cf7747feef6af0772902be77c5a33a` | 单文件 | RELEASE BLOCKER |
| `aarch64-android14-6.1_kernelsu.ko` | 700,824 | `e1f9dd5786515bc872a2fdd4c3167d4416c5bbfeea3f12b26cf7ad0fe473669d` | 单文件 | RELEASE BLOCKER |
| `aarch64-android15-6.6_kernelsu.ko` | 554,088 | `87cb4d0827693d5c2b0d4e642f647ce979dd1a632df1cef6aaa1e681af9dc1f9` | 单文件 | RELEASE BLOCKER |
| `aarch64-android16-6.12_kernelsu.ko` | 652,640 | `df145232fb8672bf4db5abac2d23f514a01089850fb4db78535bd683e71c5808` | 单文件 | RELEASE BLOCKER |
| `aarch64-android17-6.18_kernelsu.ko` | 609,816 | `0cfd0976e782d692450edc4cc214b689858b8581668cd28c88eec71e5c08f62f` | 单文件 | RELEASE BLOCKER |
| `ksuinit` | 608,096 | `1cf1569a0e464582759367d7bd0ed1b71341d7f5ab99e0b468051747cac356a2` | 单文件 | RELEASE BLOCKER |
| `xudc` | 21,586,848 | `43b11c42d2b3078e9adf52cbfb79c773903f3c92120cc98566b8515e3a1498f7` | 单文件 | RELEASE BLOCKER |

SBOM 中的 `sourceByteMatch` 记录已复核的构建树文件比对。合并进入 DEX 的依赖、嵌套 APK 和 JAR、Rust ELF 的内嵌资产及逐项许可证尚未完全展开。组件上下游、版本、配方和准确授权分别见 [来源与构建](SOURCE_PROVENANCE.md)、[许可](THIRD_PARTY_LICENSE_AUDIT.md) 和 [授权](REDISTRIBUTION_AUTHORIZATION.md)。
