// 引导事务的纯决策层：不碰文件系统、不读 Android 属性、不依赖 anyhow。
//
// 这份文本被两处消费：
//   1. `boot_txn.rs` 用 `include!` 引进来 —— 设备上真正执行的就是这里；
//   2. `_scratch/next-31455/boottest` 的 host 测试 harness 直接 include 同一份文件，
//      所以 `rustc --test` 跑到的决策逻辑和设备构建里的一字不差。
//
// WHY：真机反馈“刷了新的 XEC 内核，重启有时却回到原厂/上一个内核”。事务本身没有
// 写错分区，问题出在“什么时候该还原”判得太粗：
//   * Armed 阶段把“分区内容和 arm 的哈希不一样”一律当成“我们的写入没生效”，直接
//     把 prepare 备份写回去。可是之后的任何一次刷写（AnyKernel3、fastboot、又一次
//     直接安装、别的管理器）都会改变分区内容 —— 这时还原等于拿旧镜像覆盖刚刷进去
//     的新内核。
//   * Observed 阶段只看“连续几次没走到 commit”就还原，只看“连续几次没走到 commit”，
//     完全不看分区里现在是不是还是我们刷进去的那个镜像；事务在磁盘上留到下一次刷写
//     之后，同样会覆盖新镜像。
//   * force 重刷（管理器每次直接安装都会带 --force）会把上一次未确认事务的回滚基线
//     换成“刚写进分区、还从没启动过”的镜像；之后回滚落到的就是一个从未验证过的
//     内核，用户看到的就是“回到上一个刷进去的内核”。
//   * 还原时把 boot 和 init_boot 的备份一起写回，但一次直接安装只写一个分区；另一个
//     分区若在此期间被第三方刷过，会被旧备份盖掉。
//
// 关键证据：刷写成功之后 `boot_txn::confirm_flash()` 会回读分区，并在验证通过时写一个
// “写入已验证”标记。Armed 阶段读到这个标记时，“分区内容不是我们的镜像”只可能是
// **之后又有别人写了它**，此时绝不能还原（还原 = 用旧镜像盖掉更新的内核）；没有标记
// 才按“我们的写入没落盘 / 写了一半”处理，保留 fail-closed 的回滚。
//
// 可见性用 `pub` 而不是 `pub(crate)`：外层 `boot_txn` 是 crate 根的私有模块，
// `clippy::redundant_pub_crate`（nursery）只放过 `pub`（同 main.rs/boot_patch.rs 的注释）。

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    Prepared,
    Armed,
    Observed,
    RollingBack,
}

impl Phase {
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Prepared => "prepared",
            Self::Armed => "armed",
            Self::Observed => "observed",
            Self::RollingBack => "rolling_back",
        }
    }

    #[must_use]
    pub fn parse(value: &str) -> Option<Self> {
        match value {
            "prepared" => Some(Self::Prepared),
            "armed" => Some(Self::Armed),
            "observed" => Some(Self::Observed),
            "rolling_back" => Some(Self::RollingBack),
            _ => None,
        }
    }
}

/// 目标分区当前内容与事务记录的比对结果。全部由调用方读分区/备份算好。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TargetProbe {
    /// 分区开头 == `arm()` 记录的新镜像哈希（我们刷的镜像还在分区里）。
    pub matches_armed: bool,
    /// 分区开头 == `prepare()` 备份里的旧镜像（我们的写入没有留下任何痕迹）。
    pub matches_backup: bool,
    /// Observed 阶段用：分区里是否还是当初刷进去的镜像；`None` = 读不出来/没有哈希。
    pub still_installed: Option<bool>,
}

impl TargetProbe {
    /// 什么都不用验的相位（Prepared/rolling_back）以及读失败时的保守默认值。
    #[must_use]
    pub const fn unknown() -> Self {
        Self {
            matches_armed: false,
            matches_backup: false,
            still_installed: None,
        }
    }
}

/// `on_post_fs_data` 该做什么。调用方负责落盘与写分区，这里只给结论。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Decision {
    /// 什么都不做（同一次启动里的重复触发、还没到判定点）。
    None,
    /// Armed → Observed：新镜像确实在分区里，且这次启动是从它起来的。
    Observe,
    /// Observed：又错过一次 commit，但还没到回滚阈值。
    CountUnhealthy,
    /// 事务已经失效：清掉状态，绝不碰分区，本次启动照常继续。
    Drop,
    /// 把 prepare 备份写回**目标分区**（只写目标分区，见 `boot_txn::restore`）。
    Restore,
}

/// 判定所需的全部事实。集中成一个结构，避免“多一个布尔参数”把调用点搞得不可读。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct BootFacts<'a> {
    pub phase: Phase,
    /// 事务 arm 时记录的 boot_id（“这次刷写是在哪一次内核启动里做的”）。
    pub txn_boot_id: &'a str,
    /// 当前这次内核启动的 boot_id。
    pub current_boot_id: &'a str,
    /// 当前内核跑在另一个槽位（A/B 回退），刷进去的镜像根本没起来。
    pub slot_fallback: bool,
    /// `confirm_flash()` 在刷写当时回读分区，确认写入确实落盘了。
    pub write_verified: bool,
    pub probe: TargetProbe,
    pub unhealthy_boots: u32,
    pub max_unhealthy_boots: u32,
}

impl BootFacts<'_> {
    /// 同一个内核启动里的重复触发（软重启 / late-load / 手工再跑一次 post-fs-data）。
    fn same_boot(&self) -> bool {
        self.txn_boot_id == self.current_boot_id
    }
}

/// 纯决策入口。`probe` 只在 Armed/Observed 有意义，其余相位传 [`TargetProbe::unknown`]。
#[must_use]
pub fn decide(facts: BootFacts<'_>) -> Decision {
    match facts.phase {
        Phase::Prepared => Decision::Drop,
        Phase::Armed => decide_armed(&facts),
        Phase::Observed => decide_observed(&facts),
        Phase::RollingBack => Decision::Restore,
    }
}

fn decide_armed(facts: &BootFacts<'_>) -> Decision {
    // 同一个 boot 里再次触发 post-fs-data（软重启 / late-load）既不能证明新镜像
    // 启动过，也不能证明它坏；保持原状，等真正的下一次开机。
    if facts.same_boot() {
        return Decision::None;
    }
    // 先看“我们刷的镜像还在不在”。A/B 回退时目标槽当然还是它（没人写过），所以
    // 这个判断必须早于任何“内容变了”的结论。
    if facts.probe.matches_armed {
        return if facts.slot_fallback {
            // 镜像还在、bootloader 却切到了另一个槽：刷进去的镜像没起来。撤销写入。
            Decision::Restore
        } else {
            Decision::Observe
        };
    }
    // 写入在刷写当时已经回读验证过：分区现在不是我们的镜像，只能是之后又有一次
    // 刷写真正生效了（AnyKernel3 / fastboot / 又一个直接安装）。还原只会用旧备份
    // 覆盖那个更新的镜像 —— 这正是用户看到的“刷了新内核，重启回到原厂/上一个内核”。
    if facts.write_verified {
        return Decision::Drop;
    }
    // 分区里还是 prepare 备份的那份旧镜像：我们的写入没有落盘（刷写失败、写前中止
    // 或被原样刷回）。要还原的东西本来就在盘上，再写一遍备份只会多一次 96MB 写盘
    // 和一次“跳过整个模块启动”；直接撤销事务。
    if facts.probe.matches_backup {
        return Decision::Drop;
    }
    // 没验证过、又不是旧镜像：最可能是写了一半。保留回滚（fail closed）。
    Decision::Restore
}

fn decide_observed(facts: &BootFacts<'_>) -> Decision {
    if facts.same_boot() {
        return Decision::None;
    }
    // 分区里已经不是我们刷的镜像：之后又有一次刷写真正生效了。回滚只会覆盖更新的
    // 镜像，而“撤销我们那次写入”已经无从谈起 —— 丢掉事务。注意这条要排在 A/B
    // 回退之前：回退目标槽若已被别人刷过，更不能碰。
    if facts.probe.still_installed == Some(false) {
        return Decision::Drop;
    }
    // A/B 回退：上一次启动已经验证过刷进去的镜像，这次 bootloader 却切走了，说明
    // 那个槽（或它的 slot 元数据）没能继续启动。目标槽里还是我们的镜像，撤销这次
    // 写入才是正确动作，也避免“在回退槽上 commit 成功”的假成功。
    if facts.slot_fallback {
        return Decision::Restore;
    }
    // 分区内容验不了（读失败 / 旧版状态）时保持旧行为：按“可能还是好镜像但没走到
    // commit”计数，宁可多等一轮也不误回滚。
    if facts.unhealthy_boots.saturating_add(1) >= facts.max_unhealthy_boots {
        Decision::Restore
    } else {
        Decision::CountUnhealthy
    }
}

/// force 重刷时，能不能沿用上一次未确认事务为这个分区留下的备份当回滚基线。
///
/// 只认“同一分区 + 同一槽位 + 备份文件仍然完整”。上一笔事务的备份是刷写前那一刻
/// 的镜像（当时正从它启动），也就是最后一份已知能开机的状态；当前分区里则可能是
/// 上一次刚写进去、还没被任何一次启动验证过的镜像。用后者当基线会把救援目标从
/// “确定能开机”降级成“从未启动过”—— 那正是“回滚后还是回到上一个内核”的来源。
#[must_use]
pub fn baseline_reusable(
    previous_partition: &str,
    previous_suffix: &str,
    partition: &str,
    suffix: &str,
    backup_intact: bool,
) -> bool {
    previous_partition == partition && previous_suffix == suffix && backup_intact
}

#[cfg(test)]
mod tests {
    use super::*;

    fn facts(phase: Phase) -> BootFacts<'static> {
        BootFacts {
            phase,
            txn_boot_id: "boot-0",
            current_boot_id: "boot-1",
            slot_fallback: false,
            write_verified: false,
            probe: TargetProbe::unknown(),
            unhealthy_boots: 0,
            max_unhealthy_boots: 2,
        }
    }

    fn probed(matches_armed: bool, matches_backup: bool) -> TargetProbe {
        TargetProbe {
            matches_armed,
            matches_backup,
            still_installed: Some(matches_armed),
        }
    }

    fn observed_probe(still_installed: Option<bool>) -> TargetProbe {
        TargetProbe {
            matches_armed: still_installed == Some(true),
            matches_backup: false,
            still_installed,
        }
    }

    #[test]
    fn same_boot_never_rolls_back() {
        for phase in [Phase::Armed, Phase::Observed] {
            let mut input = facts(phase);
            input.current_boot_id = "boot-0";
            input.probe = probed(false, false);
            assert_eq!(decide(input), Decision::None);
        }
    }

    #[test]
    fn armed_observes_when_the_flashed_image_is_installed() {
        let mut input = facts(Phase::Armed);
        input.probe = probed(true, true);
        input.write_verified = true;
        assert_eq!(decide(input), Decision::Observe);
    }

    #[test]
    fn armed_verified_write_replaced_by_a_later_flash_is_dropped() {
        // 复现用户症状的主路径：刷完（回读验证过）之后没重启，用户又用 AK3 /
        // fastboot 刷了另一个内核；下次开机的 post-fs-data 看到分区内容不是我们
        // 的镜像。旧实现会在这里写回 prepare 备份，把新内核盖掉。
        let mut input = facts(Phase::Armed);
        input.probe = probed(false, false);
        input.write_verified = true;
        assert_eq!(decide(input), Decision::Drop);
    }

    #[test]
    fn armed_write_that_never_landed_is_dropped_not_restored() {
        // 分区内容仍是 prepare 备份里的旧镜像：没有任何东西需要回滚。
        let mut input = facts(Phase::Armed);
        input.probe = probed(false, true);
        assert_eq!(decide(input), Decision::Drop);
    }

    #[test]
    fn armed_unknown_content_keeps_the_rollback() {
        // 既不是新镜像也不是旧镜像、又没拿到写入验证：可能是写了一半。保留回滚。
        let mut input = facts(Phase::Armed);
        input.probe = probed(false, false);
        assert_eq!(decide(input), Decision::Restore);
    }

    #[test]
    fn armed_slot_fallback_restores_before_the_hash_check() {
        // 目标槽哈希当然还是对的（没人写过它），但新镜像没起来。
        let mut input = facts(Phase::Armed);
        input.slot_fallback = true;
        input.probe = probed(true, false);
        assert_eq!(decide(input), Decision::Restore);
    }

    #[test]
    fn armed_slot_fallback_with_a_foreign_target_is_dropped() {
        // 回退了，但目标槽已经被别人刷过：不碰它。
        let mut input = facts(Phase::Armed);
        input.slot_fallback = true;
        input.probe = probed(false, false);
        input.write_verified = true;
        assert_eq!(decide(input), Decision::Drop);
    }

    #[test]
    fn prepared_is_discarded_without_writing_a_partition() {
        assert_eq!(decide(facts(Phase::Prepared)), Decision::Drop);
    }

    #[test]
    fn observed_stale_transaction_never_clobbers_a_later_flash() {
        // 复现用户症状：Observed 之后又刷了一次（AnyKernel3 / fastboot），分区里已经
        // 不是我们刷的镜像。旧实现会在第 2 次启动时把旧备份写回去，覆盖掉新内核。
        let mut input = facts(Phase::Observed);
        input.probe = observed_probe(Some(false));
        input.unhealthy_boots = 5;
        assert_eq!(decide(input), Decision::Drop);
    }

    #[test]
    fn observed_slot_fallback_undoes_the_flashed_slot() {
        // 上一次启动验证过新镜像，这一次 bootloader 却回退了：目标槽里还是我们的
        // 镜像，撤销写入；同时不能在回退槽上把事务 commit 成成功。
        let mut input = facts(Phase::Observed);
        input.slot_fallback = true;
        input.probe = observed_probe(Some(true));
        assert_eq!(decide(input), Decision::Restore);
    }

    #[test]
    fn observed_foreign_target_wins_over_slot_fallback() {
        let mut input = facts(Phase::Observed);
        input.slot_fallback = true;
        input.probe = observed_probe(Some(false));
        assert_eq!(decide(input), Decision::Drop);
    }

    #[test]
    fn observed_tolerates_one_missed_commit() {
        let mut input = facts(Phase::Observed);
        input.probe = observed_probe(Some(true));
        assert_eq!(decide(input), Decision::CountUnhealthy);
        input.unhealthy_boots = 1;
        assert_eq!(decide(input), Decision::Restore);
    }

    #[test]
    fn observed_unreadable_target_keeps_the_old_counting_behaviour() {
        let mut input = facts(Phase::Observed);
        input.probe = observed_probe(None);
        assert_eq!(decide(input), Decision::CountUnhealthy);
    }

    #[test]
    fn rolling_back_keeps_retrying_the_restore() {
        let mut input = facts(Phase::RollingBack);
        input.unhealthy_boots = 3;
        assert_eq!(decide(input), Decision::Restore);
    }

    #[test]
    fn force_baseline_requires_same_partition_slot_and_an_intact_backup() {
        assert!(baseline_reusable("boot", "_a", "boot", "_a", true));
        assert!(!baseline_reusable("boot", "_a", "boot", "_b", true));
        assert!(!baseline_reusable("boot", "_a", "init_boot", "_a", true));
        assert!(!baseline_reusable("boot", "_a", "boot", "_a", false));
    }
}
