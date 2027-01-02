package me.weishu.kernelsu.ui.screen.modulerepo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.model.RepoModule
import me.weishu.kernelsu.ui.design.glass.xGlassBody
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcRadius
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.TopDownloads
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
internal fun LazyItemScope.RepoModuleCard(
    module: RepoModule,
    backdrop: LayerBackdrop?,
    onClick: () -> Unit,
    compact: Boolean,
) {
    Card(
        cornerRadius = XcRadius.md,
        modifier = Modifier
            .animateItem()
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp)
            .xGlassBody(backdrop = backdrop, shape = Xc.shapes.md),
        colors = CardDefaults.defaultColors(color = Color.Transparent),
        insideMargin = PaddingValues(16.dp),
        showIndication = true,
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Column {
            RepoModuleHeading(module = module, showStars = compact)
            RepoModuleIdentity(module = module)
            if (!compact) {
                RepoModuleFooter(module = module)
            }
        }
    }
}

@Composable
private fun RepoModuleHeading(
    module: RepoModule,
    showStars: Boolean,
) {
    if (module.moduleName.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = module.moduleName,
            fontSize = Xc.type.body,
            fontWeight = FontWeight(550),
            color = colorScheme.onSurface,
        )
        if (module.metamodule) {
            MetaBadge()
        }
        if (showStars) {
            Spacer(Modifier.weight(1f))
            RepoStars(module.stargazerCount)
        }
    }
}

@Composable
private fun MetaBadge() {
    val background = colorScheme.tertiaryContainer.copy(alpha = 0.6f)
    val tint = colorScheme.onTertiaryContainer.copy(alpha = 0.8f)
    Text(
        text = "META",
        fontSize = Xc.type.sub,
        color = tint,
        modifier = Modifier
            .padding(start = 6.dp)
            .clip(Xc.shapes.xs)
            .background(background)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        fontWeight = FontWeight(750),
        maxLines = 1,
    )
}

@Composable
private fun RepoModuleIdentity(module: RepoModule) {
    if (module.moduleId.isNotEmpty()) {
        Text(
            text = "ID: ${module.moduleId}",
            fontSize = Xc.type.sub,
            fontWeight = FontWeight(550),
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
    Text(
        text = "${stringResource(R.string.module_author)}: ${module.authors}",
        fontSize = Xc.type.sub,
        modifier = Modifier.padding(bottom = 1.dp),
        fontWeight = FontWeight(550),
        color = colorScheme.onSurfaceVariantSummary,
    )
    if (module.summary.isNotEmpty()) {
        Text(
            text = module.summary,
            fontSize = Xc.type.body,
            color = colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 2.dp),
            overflow = TextOverflow.Ellipsis,
            maxLines = 4,
        )
    }
}

@Composable
private fun RepoModuleFooter(module: RepoModule) {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 8.dp),
        thickness = 0.5.dp,
        color = colorScheme.outline.copy(alpha = 0.5f),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RepoStars(module.stargazerCount)
        Spacer(Modifier.weight(1f))
        if (module.latestReleaseTime.isNotEmpty()) {
            Text(
                text = module.latestReleaseTime,
                fontSize = Xc.type.sub,
                color = colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun RepoStars(count: Int) {
    if (count <= 0) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = MiuixIcons.TopDownloads,
            contentDescription = stringResource(R.string.module_repos_sort_stars),
            tint = colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = count.toString(),
            fontSize = Xc.type.sub,
            color = colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
