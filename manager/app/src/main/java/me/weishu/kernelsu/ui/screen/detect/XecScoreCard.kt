package me.weishu.kernelsu.ui.screen.detect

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
import me.weishu.kernelsu.ui.screen.home.XecRank
import me.weishu.kernelsu.ui.screen.home.XecScoreItem
import me.weishu.kernelsu.ui.screen.home.XecScoreResult
import top.yukonga.miuix.kmp.basic.Text

/**
 * XEC Score 大卡（检测页专用，2026-11-18）。
 *
 * 布局：左侧超大分数 + 徽章 | 右侧 3×3 网格 | 下方统计行
 * - 分数使用深色背景 `#1C1C22`，白色数字
 * - 徽章：S/A/B/C/D 分别用不同颜色背景 + 白字
 * - 网格：9 个 30×30 dp 的小格子，绿✓/红✕，圆角 8dp
 * - 统计行：「X 项检查 · Y 项通过」灰色小字
 */
@Composable
fun XecScoreCard(result: XecScoreResult) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xFF1C1C22))
            .border(1.dp, Xc.colors.glassRim, shape)
            .padding(16.dp)
    ) {
        Column {
            // 上半部：分数 + 网格
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 左侧：分数 + 徽章
                Column(
                    modifier = Modifier.width(80.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = result.total.toString(),
                        fontSize = 48.sp,
                        fontWeight = FontWeight(650),
                        color = Color.White,
                    )
                    Spacer(Modifier.height(6.dp))
                    // 徽章：显示 rank（S/A/B/C/D）
                    XecRankBadge(rank = result.rank)
                }

                // 右侧：3×3 网格
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 分三行显示 9 项
                    for (row in 0 until 3) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            for (col in 0 until 3) {
                                val index = row * 3 + col
                                if (index < result.items.size) {
                                    XecGridCell(item = result.items[index])
                                } else {
                                    Box(Modifier.size(30.dp)) // 占位
                                }
                            }
                        }
                    }
                }
            }

            // 下方：统计行
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${result.items.size} 项检查 · ${result.passed} 项通过",
                    fontSize = 13.sp,
                    color = Xc.colors.textMuted,
                )
            }
        }
    }
}

/**
 * 3×3 网格里的一个小格子（30×30 dp）。
 *
 * 绿色背景 + 白色 ✓（通过）
 * 红色背景 + 白色 ✕（失败）
 */
@Composable
private fun XecGridCell(item: XecScoreItem) {
    val (bgColor, symbol) = if (item.ok) {
        Pair(Color(0xFF34A853), "✓")
    } else {
        Pair(Color(0xFFF53F3F), "✕")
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
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}

/**
 * XEC Rank 徽章（A/B/C/D/S）。
 *
 * 颜色映射：
 * - S: 金色 (耀眼)
 * - A: 橙色 (强调)
 * - B: 蓝色 (中性)
 * - C: 灰色 (一般)
 * - D: 暗红 (低)
 */
@Composable
private fun XecRankBadge(rank: XecRank) {
    val (bgColor, text) = when (rank) {
        XecRank.S -> Pair(Color(0xFFFFB81C), "S")
        XecRank.A -> Pair(Color(0xFFFF9402), "A")
        XecRank.B -> Pair(Color(0xFF007AFF), "B")
        XecRank.C -> Pair(Color(0xFF8E8E93), "C")
        XecRank.D -> Pair(Color(0xFFF53F3F), "D")
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50.dp))
            .background(bgColor)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}
