# 发布源码与产物溯源

## 历史发布

| 证据 | 实测 |
| --- | --- |
| 公开标签 | v31461-fb0b331f 指向 a31667e16216e895f69854b6028cdb291e32af63，本地同一 Git 对象的 version.properties 为 31443 |
| 主构建 | 47782520154，head_sha=fb0b331f9943257e567177e7b567fbae6efdb79f，version.properties 为 31461 |
| LKM 构建 | 47784206318，head_sha 与主构建同为 fb0b331f9943257e567177e7b567fbae6efdb79f |
| APK | 实发 versionCode 31461，13 个发出资产与 GitHub 摘要逐一匹配。公开构建元数据可见，代表性 CI artifact 未认证下载返回 401，资产与全部构建输入尚未闭合 |
| 当前工作树 | codex/next-31455，HEAD ff509fbac15b83e7c60a3995b2aab14ca5ba2422，版本 31461。含审计前未提交的前后端改动。本轮发布守卫检查了当前版本冲突 |

[API 记录](../../_scratch/next-31455/release-qualification-20261211/historical-release-recheck.json) · [主构建](https://github.com/byBOOK10086/XECKernelPro/actions/runs/47782520154) · [LKM 构建](https://github.com/byBOOK10086/XECKernelPro/actions/runs/47784206318)

## 独立组件溯源

| 组件 | 版本、来源与配方 | 证据缺口 |
| --- | --- | --- |
| Manager DEX/JNI | 构建提交 fb0b331f，build-xecpro.yml、Manager Gradle/CMake | 实际解析依赖、缩减配置及源码包的字节和构建对应 |
| libxeccli.so / xudc、ksuinit | 项目构建 31461，crate 0.1.0 / 2.0.0。对应 ksud.yml、ksuinit.yml。先前实测 llvm-strip 关系匹配 libxeccli.so | Rust 嵌入清单、依赖图和完整输入 |
| Magisk | v30.7，9 条固定摘要与上游对照。打包配方见 build-xecpro.yml | 准确源码入口及随包 GPL 材料 |
| KPatch-Next | 0.13.5-2，kpimg 固定摘要，kptools-android 经 strip 后匹配 libxecimgtool.so | 对应源码、构建改动及许可材料 |
| libsu / GhostLock | libsu 6.0.0 为声明版本。GhostLock vendor 固定 4ebc726b9001d79f3c374c917d51569e310df6bc | 实际解析 artifact、二进制到修订关联和准确 NOTICE |
| TA | v5.53.1 / 50058，vendor 5c5e49751dd844ea446c7250f09082dc61489f81。resetprop-rs 0.2.0 / 4646d28a2de49c139025abc5f6d0357cd863320d。build-builtin-modules.sh | aapt、WebUI、字体、二进制准确版本及构建图 |
| TEE | carrier v7.1.0-omk1.3.0 / 701。OMY 修订 7742865b40643c8ae0f66e03f2f77f8c23b6acfc，上游 artifact 14707335448。引擎条目与 vendor 快照匹配 | 上游 artifact 字节、可访问完整源码、AOSP 各构件修订及授权 |
| 两份随包敏感资产 | SBOM 记录路径和 SHA-256，历史构建树的固定字节可追溯 | 真实来源、权属及本版本授权 |

| LKM KMI | 来源记录 | 每项待补 |
| --- | --- | --- |
| Android 12 / 5.10 | 47784206318，.ko 的 vermagic 为 5.10.252-dirty | 确切 GKI/DDK、配置、补丁、Module.symvers、构建配方 |
| Android 13 / 5.10 | 同一运行，5.10.245 | 同上 |
| Android 13 / 5.15 | 同一运行，5.15.202-android13-5.15.202_r00-dirty | 同上 |
| Android 14 / 5.15 | 同一运行，5.15.202-dirty | 同上 |
| Android 14 / 6.1 | 同一运行，6.1.166-dirty | 同上 |
| Android 15 / 6.6 | 同一运行，6.6.127-4k-g46a034eca005-dirty | 同上 |
| Android 16 / 6.12 | 同一运行，6.12.76-4k | 同上 |
| Android 17 / 6.18 | 同一运行，6.18.32-4k-g47cc22554442-dirty | 同上 |

[包与条目摘要](RELEASE_COMPONENT_INVENTORY.md) · [组件字节对照](../../_scratch/next-31455/review-20261211/release-31461/component-comparisons.json) · [内核模块元数据](../../_scratch/next-31455/review-20261211/release-lkm-modinfo.log)
