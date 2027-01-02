package me.weishu.kernelsu.ui.component

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Text

/**
 * 开发者名单：结构化 + 双列。
 *
 * 旧实现把整份名单塞进 `home_developers_list` 一个 CDATA 字符串，UI 只能画成
 * 一大段 `Text`，类别和成员之间没有列、没有边界。这里把“组 -> 成员”建成数据，
 * 每组标题下用两列成员卡片渲染；联系方式放在姓名下面一行。
 */
private data class DeveloperMember(
    val name: String,
    val contact: String,
)

private data class DeveloperGroup(
    @param:StringRes val title: Int,
    val members: List<DeveloperMember>,
)

private val DeveloperGroups = listOf(
    DeveloperGroup(
        R.string.developers_group_authors,
        listOf(DeveloperMember("XEC", "3228636402")),
    ),
    DeveloperGroup(
        R.string.developers_group_icon,
        listOf(
            DeveloperMember("阿零不是阿麟", "3068258374"),
            DeveloperMember("今天蕾姆了吗", "2941123540"),
        ),
    ),
    DeveloperGroup(
        R.string.developers_group_ui,
        listOf(
            DeveloperMember("XEC", "3228636402"),
            DeveloperMember("小Y", "3961592339"),
            DeveloperMember("橙子", "370753004"),
        ),
    ),
    DeveloperGroup(
        R.string.developers_group_testing,
        listOf(
            DeveloperMember("永雏塔菲喵", "1658998584"),
            DeveloperMember("江不辞", "3318621299"),
            DeveloperMember("阿零不是阿麟", "3068258374"),
            DeveloperMember("小Y", "3961592339"),
            DeveloperMember("力克千均", "602432323"),
            DeveloperMember("贝利亚大王", "3483361380"),
            DeveloperMember("大表哥", "381283226"),
            DeveloperMember("薇尔莉特", "1941333061"),
            DeveloperMember("我曾是少年。", "1187779562"),
            DeveloperMember("廿二序", "3917257393"),
            DeveloperMember("花香蝶自来", "2815014730"),
        ),
    ),
    DeveloperGroup(
        R.string.developers_group_modules,
        listOf(DeveloperMember("微微微", "2898395199")),
    ),
    DeveloperGroup(
        R.string.developers_group_ak3,
        listOf(DeveloperMember("凌洛", "3239554101")),
    ),
    DeveloperGroup(
        R.string.developers_group_api,
        listOf(DeveloperMember("疑问小猫", "3301237007")),
    ),
)

@Composable
fun DeveloperListDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
) {
    XDialog(show = show, onDismissRequest = onDismissRequest, maxWidth = 520.dp) {
        XDialogTitle(
            text = stringResource(R.string.home_support_title),
            summary = stringResource(R.string.home_support_content),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DeveloperGroups.forEach { group ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(group.title),
                        fontSize = Xc.type.sub,
                        fontWeight = FontWeight.SemiBold,
                        color = Xc.colors.accent,
                    )
                    group.members.chunked(2).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            row.forEach { member ->
                                DeveloperMemberCell(
                                    member = member,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.developers_acknowledgements),
                fontSize = Xc.type.caption,
                lineHeight = 17.sp,
                color = Xc.colors.textSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.developers_footer),
                fontSize = Xc.type.caption,
                color = Xc.colors.textMuted,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DeveloperMemberCell(
    member: DeveloperMember,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(vertical = 2.dp)) {
        Text(
            text = member.name,
            fontSize = Xc.type.sub,
            color = Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = member.contact,
            fontSize = Xc.type.nav,
            color = Xc.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
