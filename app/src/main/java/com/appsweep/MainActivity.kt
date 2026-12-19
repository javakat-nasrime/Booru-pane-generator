@file:OptIn(ExperimentalMaterial3Api::class)

package com.appsweep

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppSweepTheme {
                AppSweepScreen(vm)
            }
        }
    }
}

@Composable
private fun AppSweepTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun AppSweepScreen(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Rescan on every resume: picks up a usage-access grant and apps removed elsewhere.
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }

    var uninstalling by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmUninstall by remember { mutableStateOf(false) }

    val uninstallLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val finished = uninstalling ?: return@rememberLauncherForActivityResult
        uninstalling = vm.nextUninstall(finished)
    }
    // Launch the next dialog whenever the queue head changes.
    androidx.compose.runtime.LaunchedEffect(uninstalling) {
        uninstalling?.let { uninstallLauncher.launch(uninstallIntent(it)) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("App Sweep") },
                actions = { OverflowMenu(vm) },
            )
        },
        bottomBar = {
            if (state.selected.isNotEmpty()) {
                SelectionBar(
                    count = state.selected.size,
                    bytes = state.selectedBytes,
                    onExport = { shareText(context, vm.adbScript()) },
                    onUninstall = { confirmUninstall = true },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!state.loading && !state.hasUsageAccess) UsageAccessBanner(context)
            FilterBar(state.filters, vm::setFilters)
            Summary(state)
            HorizontalDivider()
            when {
                state.loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }
                state.visible.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                    Text("No apps match these filters.", style = MaterialTheme.typography.bodyLarge)
                }
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
                    items(state.visible, key = { it.packageName }) { app ->
                        AppRow(
                            app = app,
                            hasUsageAccess = state.hasUsageAccess,
                            selected = app.packageName in state.selected,
                            onToggle = { vm.toggle(app.packageName) },
                            onInfo = { context.startActivity(appDetailsIntent(app.packageName)) },
                        )
                    }
                }
            }
        }
    }

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text("Uninstall ${state.selected.size} ${if (state.selected.size == 1) "app" else "apps"}?") },
            text = {
                Text(
                    "Frees about ${formatBytes(state.selectedBytes)}. App data, including " +
                        "local game saves, is deleted. Android asks you to confirm each app."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUninstall = false
                    uninstalling = vm.startUninstall()
                }) { Text("Start") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUninstall = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun OverflowMenu(vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Select all shown") }, onClick = {
                vm.selectAllVisible(); open = false
            })
            DropdownMenuItem(text = { Text("Clear selection") }, onClick = {
                vm.clearSelection(); open = false
            })
            DropdownMenuItem(text = { Text("Rescan") }, onClick = {
                vm.refresh(); open = false
            })
        }
    }
}

@Composable
private fun UsageAccessBanner(context: Context) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Usage access needed", fontWeight = FontWeight.Bold)
            Text(
                "Sizes and last-used times need usage access. Find App Sweep in the list and turn it on.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.size(8.dp))
            Button(onClick = {
                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }) { Text("Open settings") }
        }
    }
}

@Composable
private fun FilterBar(filters: Filters, update: ((Filters) -> Filters) -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(
            value = filters.query,
            onValueChange = { q -> update { it.copy(query = q) } },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (filters.query.isNotEmpty()) {
                    IconButton(onClick = { update { it.copy(query = "") } }) {
                        Icon(Icons.Filled.Clear, "Clear search")
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(CategoryFilter.entries, filters.category, { it.label }) { c ->
                update { it.copy(category = c) }
            }
            ChoiceChip(UnusedFilter.entries, filters.unused, { it.label }) { u ->
                update { it.copy(unused = u) }
            }
            ChoiceChip(SortOrder.entries, filters.sort, { "Sort: " + it.label }) { s ->
                update { it.copy(sort = s) }
            }
            FilterChip(
                selected = filters.hideSystem,
                onClick = { update { it.copy(hideSystem = !it.hideSystem) } },
                label = { Text("Hide system") },
            )
        }
    }
}

@Composable
private fun <T> ChoiceChip(
    options: List<T>,
    current: T,
    label: (T) -> String,
    onPick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = current != options.first(),
            onClick = { open = true },
            label = { Text(label(current)) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option)) },
                    onClick = { onPick(option); open = false },
                )
            }
        }
    }
}

@Composable
private fun Summary(state: UiState) {
    val since = if (state.hasUsageAccess && state.usageDataSince > 0) {
        " · usage data since ${formatDate(state.usageDataSince)}"
    } else ""
    Text(
        "${state.visible.size} ${if (state.visible.size == 1) "app" else "apps"} · ${formatBytes(state.visibleBytes)}$since",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun AppRow(
    app: AppEntry,
    hasUsageAccess: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })
        AppIcon(app.packageName)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    app.label,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (app.sizeKnown) formatBytes(app.totalBytes) else "–",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            val lastUsed = when {
                !hasUsageAccess -> "Last used: unknown"
                app.lastUsed == 0L -> "No use recorded"
                else -> "Used ${formatAgo(app.lastUsed)} · ${formatDuration(app.foregroundMillis)} total"
            }
            Text(
                lastUsed,
                style = MaterialTheme.typography.bodySmall,
                color = if (hasUsageAccess && app.lastUsed == 0L) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val tags = buildList {
                add(app.categoryTitle ?: "Uncategorized")
                add(
                    when {
                        app.fromPlayStore -> "Play Store"
                        app.installer == null -> if (app.isSystem) "Preinstalled" else "Sideloaded"
                        else -> "via ${app.installer}"
                    }
                )
                if (app.isSystem) add("System")
                add("Installed ${formatDate(app.firstInstallTime)}")
            }
            Text(
                tags.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onInfo) { Icon(Icons.Outlined.Info, "App info") }
    }
}

private val iconCache = LruCache<String, ImageBitmap>(400)

@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val sizePx = with(androidx.compose.ui.platform.LocalDensity.current) { 40.dp.roundToPx() }
    val icon by produceState(iconCache.get(packageName), packageName) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.packageManager.getApplicationIcon(packageName)
                        .toBitmap(sizePx, sizePx).asImageBitmap()
                }.getOrNull()?.also { iconCache.put(packageName, it) }
            }
        }
    }
    Box(Modifier.size(40.dp)) {
        icon?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun SelectionBar(count: Int, bytes: Long, onExport: () -> Unit, onUninstall: () -> Unit) {
    BottomAppBar {
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text("$count selected", fontWeight = FontWeight.Bold)
            Text(formatBytes(bytes), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = onExport) { Text("adb script") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onUninstall) { Text("Uninstall") }
        Spacer(Modifier.width(8.dp))
    }
}

private fun uninstallIntent(pkg: String) =
    Intent(Intent.ACTION_DELETE, Uri.fromParts("package", pkg, null))

private fun appDetailsIntent(pkg: String) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))

private fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "App Sweep uninstall script")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, "Export adb script"))
}
