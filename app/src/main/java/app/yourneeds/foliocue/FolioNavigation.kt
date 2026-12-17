package app.yourneeds.foliocue

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal data class MenuItem(val label: Int, val selected: Boolean = false, val icon: Int? = null,
                             val supporting: String? = null, val action: () -> Unit)

@Composable
internal fun FolioDrawer(
    title: String, destinations: List<MenuItem>, brand: Boolean = false,
    bottomItem: MenuItem? = null, profileItem: MenuItem? = null,
    content: @Composable (() -> Unit) -> Unit,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = drawer.isOpen, drawerContent = {
        ModalDrawerSheet {
            Column(Modifier.fillMaxHeight().padding(12.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (brand) {
                        AudilegeWordmark(Modifier.width(215.dp))
                    } else {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(12.dp))
                destinations.forEach { item ->
                    NavigationDrawerItem(
                        label = {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(stringResource(item.label))
                                item.supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        },
                        shape = AudilegeLayout.controlShape,
                        icon = item.icon?.let { drawable -> { Icon(painterResource(drawable), null, tint = when (drawable) {
                            R.drawable.shelf_podcast -> mediaAccent("podcast")
                            R.drawable.shelf_headphones -> mediaAccent("audio")
                            R.drawable.shelf_along -> mediaAccent("audilege")
                            else -> if (item.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        }) } },
                        selected = item.selected,
                        onClick = {
                            scope.launch {
                                drawer.close()
                                item.action()
                            }
                        },
                    )
                }
            }
            if (bottomItem != null || profileItem != null) HorizontalDivider(Modifier.padding(vertical = 8.dp))
            listOfNotNull(profileItem, bottomItem).forEach { item ->
                NavigationDrawerItem(label = { Column {
                    Text(stringResource(item.label))
                    item.supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                } }, selected = item.selected,
                    icon = item.icon?.let { drawable -> { Icon(painterResource(drawable), null) } },
                    onClick = { scope.launch { drawer.close(); item.action() } })
            }
            if (brand && bottomItem != null) {
                val context = androidx.compose.ui.platform.LocalContext.current
                val version = remember(context) {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                }
                TextButton(onClick = { scope.launch { drawer.close(); bottomItem.action() } }) {
                    Text("Audilege $version", style = MaterialTheme.typography.labelSmall)
                }
            }
            }
        }
    }) {
        content { scope.launch { drawer.open() } }
    }
}

@Composable
internal fun AudilegeWordmark(modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    Image(
        painter = painterResource(R.drawable.audilege_wordmark),
        contentDescription = stringResource(R.string.audilege_brand),
        modifier = modifier.aspectRatio(1672f / 472f),
        colorFilter = if (dark) ColorFilter.tint(MaterialTheme.colorScheme.primary) else null,
    )
}

@Composable
internal fun SystemBarAppearance(activity: MainActivity) {
    val lightSurface = MaterialTheme.colorScheme.surface.luminance() > .45f
    DisposableEffect(activity, lightSurface) {
        val window = activity.window
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = lightSurface
        controller.isAppearanceLightNavigationBars = lightSurface
        onDispose {}
    }
}

internal val LocalShortWindow = compositionLocalOf { false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolioBar(
    title: String, openMenu: (() -> Unit)? = null, back: (() -> Unit)? = null,
    overflow: List<MenuItem> = emptyList(), backEnabled: Boolean = true,
    backLabel: Int = R.string.back, brand: Boolean = false, actions: @Composable RowScope.() -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    val compact = LocalShortWindow.current
    TopAppBar(
        expandedHeight = if (compact) 48.dp else 64.dp,
        title = {
            if (brand) AudilegeWordmark(Modifier.width(120.dp))
            else BoxWithConstraints {
                val small = compact || maxWidth < 85.dp * LocalDensity.current.fontScale
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
            }
        },
        navigationIcon = {
            if (back != null) IconButton(onClick = back, enabled = backEnabled) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(backLabel))
            } else if (openMenu != null) IconButton(onClick = openMenu) {
                Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
            }
        },
        actions = {
            actions()
            if (overflow.isNotEmpty()) Box {
                IconButton(onClick = { expanded = true }) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.open_menu))
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.appVolumeKeys()) {
                    AppVolumeFeedback()
                    overflow.forEach { item ->
                        DropdownMenuItem(text = { Text(stringResource(item.label)) }, onClick = {
                            expanded = false
                            item.action()
                        })
                    }
                }
            }
        },
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}
