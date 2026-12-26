package com.automattic.simplenote.compose

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R

internal object ShareSheetTags {
    const val URL = "share_url"
    const val COPY_LINK = "share_copy_link"
    const val OPEN_LINK = "share_open_link"
    const val COLLABORATE = "share_collaborate"
    const val PUBLISH = "share_publish"
    const val UNPUBLISH = "share_unpublish"
    const val WORDPRESS = "share_wordpress"
    const val OTHER = "share_other"
}

@Immutable
internal data class ShareSheetState(val isPublished: Boolean = false, val publishedUrl: String = "")

internal class ShareSheetActions(
    val onCopyLink: () -> Unit,
    val onOpenLink: () -> Unit,
    val onCollaborate: () -> Unit,
    val onPublish: () -> Unit,
    val onUnpublish: () -> Unit,
    val onWordPressPost: () -> Unit,
    val onShare: () -> Unit,
)

@Composable
internal fun ShareSheet(state: ShareSheetState, actions: ShareSheetActions) {
    SheetColumn {
        if (state.isPublished) {
            PublishedLink(state.publishedUrl, actions)
        }
        ShareRow(
            R.string.collaborate,
            R.drawable.ic_collaborate_24dp,
            ShareSheetTags.COLLABORATE,
            actions.onCollaborate,
        )
        if (state.isPublished) {
            ShareRow(
                R.string.unpublish,
                R.drawable.ic_publish_24dp,
                ShareSheetTags.UNPUBLISH,
                actions.onUnpublish,
                iconTint = colorResource(R.color.text_button_red),
            )
        } else {
            ShareRow(R.string.publish, R.drawable.ic_publish_24dp, ShareSheetTags.PUBLISH, actions.onPublish)
        }
        ShareRow(
            R.string.wordpress_post,
            R.drawable.ic_wordpress_24dp,
            ShareSheetTags.WORDPRESS,
            actions.onWordPressPost,
        )
        ShareRow(R.string.share, R.drawable.ic_share_24dp, ShareSheetTags.OTHER, actions.onShare)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublishedLink(url: String, actions: ShareSheetActions) {
    SettingsCategoryHeader(title = stringResource(R.string.published_link))
    Row(
        modifier = Modifier.padding(horizontal = RowHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_public_24dp),
            contentDescription = null,
            modifier = Modifier.padding(end = 8.dp).size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = url,
            modifier = Modifier.testTag(ShareSheetTags.URL),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RowHorizontalPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Button(onClick = actions.onCopyLink, modifier = Modifier.testTag(ShareSheetTags.COPY_LINK)) {
            Text(stringResource(R.string.copy_link))
        }
        OutlinedIconButton(
            onClick = actions.onOpenLink,
            modifier = Modifier.testTag(ShareSheetTags.OPEN_LINK),
            // The default border takes the content colour, which is stronger than the theme's outlines
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_open_in_new_24dp),
                contentDescription = stringResource(R.string.open_published_link),
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ShareRow(
    title: Int,
    @DrawableRes icon: Int,
    tag: String,
    onClick: () -> Unit,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    SettingsActionRow(
        title = stringResource(title),
        onClick = onClick,
        modifier = Modifier.testTag(tag),
        leading = { Icon(painterResource(icon), contentDescription = null, tint = iconTint) },
    )
}
