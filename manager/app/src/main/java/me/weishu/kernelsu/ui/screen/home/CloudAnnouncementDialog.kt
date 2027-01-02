package me.weishu.kernelsu.ui.screen.home

import me.weishu.kernelsu.ui.design.token.Xc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.cloud.CloudAnnouncementRepository
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

/**
 * 主页云端公告弹窗：内容来自 [CloudAnnouncementRepository]，纯文本渲染。
 * 有 url 时显示「查看详情」，否则只有「我知道了」。
 */
@Composable
internal fun CloudAnnouncementDialog(
    announcement: CloudAnnouncementRepository.Announcement,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    XDialog(show = true, onDismissRequest = onDismiss) {
        XDialogTitle(text = announcement.title.ifBlank { stringResource(R.string.cloud_announcement_default_title) })
        Column(
            modifier = Modifier.fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(announcement.message, fontSize = Xc.type.sub)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val url = announcement.url
            if (url != null) {
                TextButton(
                    text = stringResource(R.string.cloud_announcement_detail),
                    onClick = { onDismiss(); onOpenUrl(url) },
                    modifier = Modifier.weight(1f),
                )
            }
            TextButton(
                text = stringResource(R.string.cloud_announcement_ok),
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
