package com.automattic.simplenote.compose

import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.DisplayUtils

// The View world's padding_list_bottom: keeps the last row clear of the FAB.
internal val ListBottomPadding = 88.dp

// The View toolbar pinned contentInsetStart to toolbar_title_keyline (72dp); the M3 TopAppBar
// places the title right after the 48dp navigation slot + 4dp window padding, so 20dp closes
// the gap to the keyline.
internal val TitleKeylinePadding = 20.dp

@Composable
internal fun SimplenoteTopAppBar(
    title: String,
    onNavigateBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    SimplenoteTopAppBar(
        title = {
            Text(
                text = title,
                modifier = Modifier.padding(start = TitleKeylinePadding),
            )
        },
        onNavigateBack = onNavigateBack,
        actions = actions,
    )
}

@Composable
internal fun SearchableTopAppBar(
    title: String,
    searchHint: String,
    searchContentDescription: String,
    searchExpanded: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchExpand: () -> Unit,
    onNavigateBack: () -> Unit,
    searchVisible: Boolean = true,
) {
    SimplenoteTopAppBar(
        title = {
            if (searchExpanded) {
                SearchField(
                    query = searchQuery,
                    hint = searchHint,
                    onQueryChange = onSearchQueryChange,
                )
            } else {
                Text(
                    text = title,
                    modifier = Modifier.padding(start = TitleKeylinePadding),
                )
            }
        },
        onNavigateBack = onNavigateBack,
        actions = {
            if (searchVisible && !searchExpanded) {
                IconButton(onClick = onSearchExpand) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search_24dp),
                        contentDescription = searchContentDescription,
                        tint = LocalSimplenoteColors.current.toolbarIcon,
                    )
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimplenoteTopAppBar(
    title: @Composable () -> Unit,
    onNavigateBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = title,
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_left_24dp),
                    contentDescription = stringResource(androidx.appcompat.R.string.abc_action_bar_up_description),
                    tint = LocalSimplenoteColors.current.toolbarIcon,
                )
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            // The deleted toolbar include drew on colorSurfaceContainerLow.
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    )
}

@Composable
private fun SearchField(
    query: String,
    hint: String,
    onQueryChange: (String) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester),
        placeholder = {
            Text(
                text = hint,
                // The SearchView hint was force-colored text_title_disabled via HtmlCompat.
                color = colorResource(R.color.text_title_disabled),
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_cross_24dp),
                        contentDescription = stringResource(
                            androidx.appcompat.R.string.abc_searchview_description_clear
                        ),
                        tint = LocalSimplenoteColors.current.toolbarIcon,
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
}

@Composable
internal fun SimplenoteEmptyView(
    @DrawableRes iconRes: Int,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    hideImageInSmallLandscape: Boolean = true,
) {
    val context = LocalContext.current
    // Read so the landscape check re-evaluates when the configuration changes.
    LocalConfiguration.current
    val hideImage = hideImageInSmallLandscape &&
        DisplayUtils.isLandscape(context) &&
        !DisplayUtils.isLargeScreen(context)
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!hideImage) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier
                    .padding(vertical = 16.dp)
                    .size(72.dp), // icon_empty
                tint = LocalSimplenoteColors.current.emptyImage,
            )
        }
        Text(
            text = title,
            modifier = Modifier
                .widthIn(max = 312.dp) // empty_width_maximum
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 20.sp, // text_empty
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                modifier = Modifier.padding(start = 28.dp, end = 28.dp, bottom = 24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 16.sp, // text_empty_button
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LongClickableAddFab(
    contentDescription: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    // M3's FloatingActionButton composable has no long-press slot, so this rebuilds it as a
    // Surface + combinedClickable with the colors Widget.Simplenote.Fab pinned (primary/onPrimary)
    // and the default M3 FAB shape and elevation.
    Surface(
        shape = FloatingActionButtonDefaults.shape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 6.dp,
    ) {
        Box(
            modifier = Modifier
                .combinedClickable(
                    role = Role.Button,
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
                .size(56.dp), // button_floating
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_add_24dp),
                contentDescription = contentDescription,
            )
        }
    }
}
