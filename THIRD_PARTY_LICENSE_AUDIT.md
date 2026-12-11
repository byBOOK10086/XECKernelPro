# 第三方许可证审计

| 资产 | 许可证据及需完成的义务 | 当前状态 |
| --- | --- | --- |
| APK 项目代码和 JNI | 仓库矩阵列原创 AGPL-3.0-or-later 与 KernelSU 派生 GPL-3.0。需以构建树对应源码、修改声明、许可文本及可获取方式覆盖实际 DEX/JNI | RELEASE BLOCKER |
| APK 依赖及 Rust 内嵌资产 | 确认实际解析版本与包内资源，提供 GPL/AGPL 对应源码及适用许可，核对 Apache、MIT、字体等第三方声明。当前 Gradle 离线解析仅反映现工作树 | RELEASE BLOCKER |
| APK Magisk 载荷 | v30.7 的 9 个条目与上游字节对应。需保留 GPL-3.0 许可、版权及准确对应源码 | RELEASE BLOCKER |
| APK KPatch-Next | 0.13.5-2 的固定资产与 strip 关系已记录。需对应源码、构建配方与 GPL-2.0 分发材料 | RELEASE BLOCKER |
| APK libsu | Gradle 声明 6.0.0，main.jar 包含 libsu RootServerMain。需实际解析制品证明、Apache-2.0 许可和适用 NOTICE | RELEASE BLOCKER |
| APK GhostLock | vendor 声明 Apache-2.0，固定修订 4ebc726b。汇总 NOTICE 指向较早修订。需确认二进制对应、版权、许可和适用 NOTICE | RELEASE BLOCKER |
| APK 和 TEE 的两份敏感资产 | 已确认字节摘要。具体来源、权属、许可与再分发依据均待补 | RELEASE BLOCKER |
| TA 脚本与 ta-enhanced | 实发 v5.53.1，vendor 声明 GPL-3.0。包内 NOTICE 指向较早基线。需本地修改、对应源码和 GPL 文本 | RELEASE BLOCKER |
| TA resetprop-rs | vendor 记录 MIT，需要确认实发对应和保留许可及版权 | RELEASE BLOCKER |
| TA aapt | 仓库声明 AOSP / Apache-2.0，需要精确修订、来源制品、许可证和适用通知 | RELEASE BLOCKER |
| TA WebUI、字体和素材 | 部分字节与构建树相符。JS、CSS、图片、翻译及字体需要分别确认准确来源、版本、许可和通知 | RELEASE BLOCKER |
| TEE carrier | 仓库记录 GPL-3.0，需对应源码及许可文本提供方式 | RELEASE BLOCKER |
| TEE OMY 与 AOSP | 历史包内含 OMY 许可材料和 AOSP Apache 文本。核对适用 GLA v4、非商业分发条件、完整对应源码和 AOSP 归属通知。包内有 README，独立 AOSP NOTICE 的完整性仍需验证 | RELEASE BLOCKER |
| 8 个 .ko | GPL-2.0。每个 KMI 分别提供对应源码、配置、补丁、DDK/GKI 修订、符号版本、配方和适用许可 | RELEASE BLOCKER |
| xudc 和 ksuinit | 按原创 AGPL-3.0-or-later 和 KernelSU 派生 GPL-3.0 的实际组件核对。需包含传递依赖与内嵌输入 | RELEASE BLOCKER |

[仓库许可证矩阵](LICENSE-MATRIX.md) · [第三方声明](THIRD_PARTY_NOTICES.md) · [字节清单](RELEASE_COMPONENT_INVENTORY.md) · [版本和源码](SOURCE_PROVENANCE.md)
