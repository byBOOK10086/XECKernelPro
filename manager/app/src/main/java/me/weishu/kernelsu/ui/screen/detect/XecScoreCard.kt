package me.weishu.kernelsu.ui.screen.detect

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcFixedPalette
import me.weishu.kernelsu.ui.design.token.XcType
import me.weishu.kernelsu.ui.screen.home.XecRank
import me.weishu.kernelsu.ui.screen.home.XecScoreItem
import me.weishu.kernelsu.ui.screen.home.XecScoreResult
import top.yukonga.miuix.kmp.basic.Text

/**
 * XEC Score 大卡（检测页）。
 *
 * 布局：左超大分数 + Rank 徽章 | 右 3×3 网格 | 下统计行
 */
@Composable
fun XecScoreCard(result: XecScoreResult) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Xc.colors.surface)
            .border(1.dp, Xc.colors.glassRim, shape)
            .padding(16.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.width(80.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Crossfade(
                        targetState = result.total,
                        animationSpec = tween(300),
                        label = "scoreTransition"
                    ) { score ->
                        Text(
                            text = score.toString(),
                            fontSize = Xc.type.scoreHero,
                            fontWeight = FontWeight(650),
                            color = Xc.colors.text,
                            lineHeight = 52.sp,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    XecRankBadge(rank = result.rank)
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    repeat(3) { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            repeat(3) { col ->
                                val index = row * 3 + col
                                if (index < result.items.size) {
                                    XecGridCell(item = result.items[index])
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = "${result.items.size} 项检查 · ${result.passed} 项通过",
                fontSize = XcType.caption,
                color = Xc.colors.textMuted,
            )
        }
    }
}

@Composable
private fun XecGridCell(item: XecScoreItem) {
    Crossfade(
        targetState = item.ok,
        animationSpec = tween(300),
        label = "gridCellTransition"
    ) { ok ->
        val (bgColor, symbol) = if (ok) {
            Pair(XcFixedPalette.successSolid, "✓")
        } else {
            Pair(XcFixedPalette.dangerSolid, "✕")
        }
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = symbol,
                fontSize = Xc.type.body,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun XecRankBadge(rank: XecRank) {
    Crossfade(
        targetState = rank,
        animationSpec = tween(300),
        label = "rankBadgeTransition"
    ) { r ->
        val (bgColor, label) = when (r) {
            XecRank.S -> Pair(XcFixedPalette.rankS, "S")
            XecRank.A -> Pair(XcFixedPalette.rankA, "A")
            XecRank.B -> Pair(XcFixedPalette.rankB, "B")
            XecRank.C -> Pair(XcFixedPalette.rankC, "C")
            XecRank.D -> Pair(XcFixedPalette.dangerSolid, "D")
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50.dp))
                .background(bgColor)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                fontSize = Xc.type.sub,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
    }
}
