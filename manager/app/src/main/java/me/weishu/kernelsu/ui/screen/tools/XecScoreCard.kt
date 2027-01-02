package me.weishu.kernelsu.ui.screen.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.screen.home.HomeUiState
import me.weishu.kernelsu.ui.screen.home.XecScore
import me.weishu.kernelsu.ui.screen.home.modeLabel
import top.yukonga.miuix.kmp.basic.Text

/**
 * XEC SCORE 卡（扁平方案 A，2026-11-09）。
 *
 * 雷达图换成"大数字 + 九格"：雷达在扁平语言里是纯装饰，而九格能一眼数出
 * 九项里过了几项（格子的颜色只分"过 / 没过"两档，不引入第二种语义）。
 *
 * 右侧三行仍是真实探针（Root / 运行模式 / 守护进程），不是设计稿里的占位数字。
 * 数据仍然只来自 [XecScore] 一处定义，这里不新造评分逻辑。
 */
@Composable
fun XecScoreCard(
    state: HomeUiState,
    onClick: () -> Unit,
) {
    Xc8Panel {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.tools_score_details), onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 17.dp),
        ) {
            // 首帧尚未探测，不能把默认值显示成 0 分、D 级或离线。
            if (!state.rootProbeSettled) {
                Text(stringResource(R.string.tools_score_pending), color = Xc.colors.textSecondary)
                return@Column
            }
            val result = remember(state) { XecScore.evaluate(state) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.xec_share_score_title),
                    style = Xc.typography.micro,
                    color = Xc.colors.textMuted,
                    modifier = Modifier.weight(1f),
                )
                RankBadge(rank = result.rank.name, healthy = result.isHealthy)
            }
            Row(
                modifier = Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = result.total.toString(),
                    fontSize = Xc.type.statHero,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                    color = Xc.colors.text,
                    modifier = Modifier.alignByBaseline(),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "/ ${result.max}",
                    fontSize = Xc.type.body,
                    fontWeight = FontWeight.SemiBold,
                    color = Xc.colors.textMuted,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Text(
                text = stringResource(R.string.xec_score_passed, result.passed, result.items.size),
                fontSize = Xc.type.sub,
                color = Xc.colors.textSecondary,
                modifier = Modifier.padding(top = 9.dp),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .height(1.dp)
                    .background(Xc.colors.glassRim),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 九格：每格对应一项，过的用墨色、没过的留描边色，一眼数得清。
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    repeat(3) { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            repeat(3) { col ->
                                val index = row * 3 + col
                                val item = result.items.getOrNull(index)
                                Box(
                                    modifier = Modifier
                                        .size(11.dp)
                                        .background(if (item?.ok == true) Xc.colors.text else Xc.colors.glassRim),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    ScoreMetric(
                        label = stringResource(R.string.xec_score_check_root),
                        value = stringResource(if (state.isRootAvailable) R.string.tools_available else R.string.tools_unavailable),
                    )
                    ScoreMetric(
                        label = stringResource(R.string.tools_mode),
                        value = state.modeLabel(),
                    )
                    ScoreMetric(
                        label = stringResource(R.string.xec_score_check_daemon),
                        value = when {
                            state.isDaemonPresent == true -> stringResource(R.string.tools_present)
                            state.isDaemonPresent == null -> stringResource(R.string.keybox_pool_unknown)
                            !state.isRootAvailable -> stringResource(R.string.keybox_pool_unknown)
                            else -> stringResource(R.string.tools_missing)
                        },
                    )
                    ScoreMetric(
                        label = stringResource(R.string.xec_score_check_tee_proof),
                        value = when (state.teeProofVerified) {
                            true -> stringResource(R.string.home_tee_proof_verified)
                            false -> stringResource(R.string.home_tee_proof_failed)
                            null -> stringResource(R.string.home_tee_proof_unknown)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RankBadge(rank: String, healthy: Boolean) {
    val tint = if (healthy) Xc.colors.success else Xc.colors.warning
    Box(
        modifier = Modifier
            .background(tint.copy(alpha = 0.12f), Xc.shapes.pill)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(
            text = stringResource(R.string.xec_score_rank, rank),
            fontSize = Xc.type.caption,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
            color = tint,
        )
    }
}

@Composable
private fun ScoreMetric(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = Xc.type.caption,
            color = Xc.colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            fontSize = Xc.type.caption,
            fontWeight = FontWeight.SemiBold,
            color = Xc.colors.text,
        )
    }
}
