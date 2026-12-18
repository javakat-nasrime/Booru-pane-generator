package app.archivecompressor.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.archivecompressor.Bulk
import app.archivecompressor.MainViewModel
import app.archivecompressor.UiState
import app.archivecompressor.core.IndexedEntry
import app.archivecompressor.core.formatBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun IndexedEntry.info(): String = buildList {
    add(formatBytes(this@info.size))
    if (width > 0) add("$width × $height")
    add(if (kind.isImage) kind.label else fileName.substringAfterLast('.', "file").uppercase())
}.joinToString(" · ")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentsScreen(s: UiState.Review, vm: MainViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var listMode by rememberSaveable { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var selection by remember { mutableStateOf(setOf<Int>()) }
    var viewerStart by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val visible = remember(s.ordered, query) {
        if (query.isBlank()) s.ordered else s.ordered.filter { it.path.contains(query.trim(), ignoreCase = true) }
    }
    val groups = remember(visible) { visible.groupBy { it.folder } }
    val showHeaders = groups.size > 1 || groups.keys.any { it.isNotEmpty() }
    val display = remember(groups, collapsed) { groups.filterKeys { it !in collapsed }.values.flatten() }
    val viewerList = remember(groups) { groups.values.flatten() }

    BackHandler {
        when {
            selection.isNotEmpty() -> selection = emptySet()
            searching -> { searching = false; query = "" }
            else -> vm.showContents(false)
        }
    }

    fun runBulk(action: Bulk, message: (Int) -> String) {
        val changed = vm.bulk(action)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (changed == 0) {
                snackbar.showSnackbar("No files changed", duration = SnackbarDuration.Short)
            } else if (snackbar.showSnackbar(message(changed), actionLabel = "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                vm.undo()
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            when {
                selection.isNotEmpty() -> TopAppBar(
                    navigationIcon = { IconButton(onClick = { selection = emptySet() }) { Icon(Icons.Default.Close, "Clear selection") } },
                    title = { Text("${selection.size} selected") },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    actions = {
                        TextButton(onClick = { selection = display.map { it.id }.toSet() }) { Text("All") }
                        TextButton(onClick = {
                            val ids = selection
                            selection = emptySet()
                            runBulk(Bulk.SetIncluded(ids, true)) { "Included $it files" }
                        }) { Text("Include") }
                        TextButton(onClick = {
                            val ids = selection
                            selection = emptySet()
                            runBulk(Bulk.SetIncluded(ids, false)) { "Excluded $it files" }
                        }) { Text("Exclude") }
                    },
                )
                searching -> TopAppBar(
                    navigationIcon = { IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") } },
                    title = {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Filter by name") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    actions = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "Clear") } },
                )
                else -> TopAppBar(
                    navigationIcon = { IconButton(onClick = { vm.showContents(false) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    title = {
                        Column {
                            Text("Contents")
                            Text(
                                "${s.summary.includedCount} of ${s.summary.fileCount} included",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Filter by name") }
                        IconButton(onClick = { listMode = !listMode }) { Icon(Icons.AutoMirrored.Filled.List, if (listMode) "Show as grid" else "Show as list") }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More actions") }
                            BulkMenu(
                                expanded = menu,
                                onDismiss = { menu = false },
                                onAction = { key ->
                                    menu = false
                                    when (key) {
                                        "nonimages" -> runBulk(Bulk.ExcludeNonImages) { "Excluded $it non-image files" }
                                        "animated" -> runBulk(Bulk.ExcludeAnimated) { "Excluded $it animated images" }
                                        "includeAll" -> runBulk(Bulk.IncludeAll) { "Included $it files" }
                                        "invert" -> runBulk(Bulk.Invert) { "Inverted $it files" }
                                        else -> dialog = key
                                    }
                                },
                            )
                        }
                    },
                )
            }
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${s.summary.includedCount} of ${s.summary.fileCount} files", style = MaterialTheme.typography.titleSmall)
                        val est = s.estimate
                        Text(
                            when {
                                s.estimating -> "Estimating…"
                                est != null -> "Result ~${formatBytes(est)}"
                                else -> formatBytes(s.archiveBytes - s.summary.excludedBytes)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (query.isNotBlank() && visible.isNotEmpty()) {
                        TextButton(onClick = { runBulk(Bulk.SetIncluded(visible.map { it.id }, false)) { "Excluded $it matching files" } }) {
                            Text("Exclude ${visible.size} shown")
                        }
                    }
                    Button(onClick = { vm.showContents(false) }) { Text("Done") }
                }
            }
        },
    ) { padding ->
        val gridState = rememberLazyGridState()
        val autoScroll = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(autoScroll.floatValue) {
            while (autoScroll.floatValue != 0f) {
                gridState.scrollBy(autoScroll.floatValue)
                delay(16)
            }
        }
        var dragBase by remember { mutableStateOf(setOf<Int>()) }
        val edge = with(LocalDensity.current) { 64.dp.toPx() }
        val thumbPx = with(LocalDensity.current) { 160.dp.roundToPx() }

        if (visible.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No files match “$query”.")
            }
        }
        LazyVerticalGrid(
            columns = if (listMode) GridCells.Fixed(1) else GridCells.Adaptive(104.dp),
            state = gridState,
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 8.dp),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(display) {
                    var anchor: Int? = null
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            gridState.entryAt(offset)?.let { id ->
                                anchor = id
                                dragBase = selection + id
                                selection = dragBase
                            }
                        },
                        onDrag = { change, _ ->
                            val a = anchor ?: return@detectDragGesturesAfterLongPress
                            gridState.entryAt(change.position)?.let { id ->
                                val i = display.indexOfFirst { it.id == a }
                                val j = display.indexOfFirst { it.id == id }
                                if (i >= 0 && j >= 0) selection = dragBase + display.subList(minOf(i, j), maxOf(i, j) + 1).map { it.id }
                            }
                            val y = change.position.y
                            autoScroll.floatValue = when {
                                y < edge -> -12f
                                y > size.height - edge -> 12f
                                else -> 0f
                            }
                        },
                        onDragEnd = { anchor = null; autoScroll.floatValue = 0f },
                        onDragCancel = { anchor = null; autoScroll.floatValue = 0f },
                    )
                },
        ) {
            groups.forEach { (folder, entries) ->
                if (showHeaders) {
                    item(key = "h:$folder", span = { GridItemSpan(maxLineSpan) }) {
                        val included = entries.count { it.id !in s.excluded }
                        FolderHeader(
                            name = folder.ifEmpty { "Top level" },
                            included = included,
                            total = entries.size,
                            expanded = folder !in collapsed,
                            onToggleExpand = { collapsed = if (folder in collapsed) collapsed - folder else collapsed + folder },
                            onToggleInclude = {
                                val include = included < entries.size
                                runBulk(Bulk.SetIncluded(entries.map { it.id }, include)) {
                                    "${if (include) "Included" else "Excluded"} $it files in ${folder.ifEmpty { "top level" }}"
                                }
                            },
                        )
                    }
                }
                if (folder !in collapsed) {
                    items(entries, key = { it.id }) { e ->
                        val excluded = e.id in s.excluded
                        val selected = e.id in selection
                        val onClick = {
                            if (selection.isNotEmpty()) selection = if (selected) selection - e.id else selection + e.id
                            else viewerStart = viewerList.indexOfFirst { it.id == e.id }
                        }
                        if (listMode) EntryRow(e, excluded, selected, vm, thumbPx, onClick) { vm.toggle(e.id) }
                        else EntryCell(e, excluded, selected, vm, thumbPx, onClick) { vm.toggle(e.id) }
                    }
                }
            }
        }
    }

    viewerStart?.let { start ->
        Viewer(viewerList, start, s.excluded, vm, onClose = { viewerStart = null })
    }
    when (dialog) {
        "firstLast" -> FirstLastDialog(onDismiss = { dialog = null }) { first, last ->
            dialog = null
            runBulk(Bulk.ExcludeFirstLast(first, last)) { "Excluded $it pages" }
        }
        "small" -> NumberDialog("Exclude small files", "Files smaller than (KB)", 20, onDismiss = { dialog = null }) { kb ->
            dialog = null
            runBulk(Bulk.ExcludeSmallerThan(kb)) { "Excluded $it files under $kb KB" }
        }
    }
}

private fun LazyGridState.entryAt(offset: Offset): Int? =
    layoutInfo.visibleItemsInfo.firstOrNull { item ->
        IntRect(item.offset, item.size).contains(IntOffset(offset.x.toInt(), offset.y.toInt()))
    }?.key as? Int


@Composable
private fun BulkMenu(expanded: Boolean, onDismiss: () -> Unit, onAction: (String) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("Exclude non-image files") }, onClick = { onAction("nonimages") })
        DropdownMenuItem(text = { Text("Exclude GIFs and animated images") }, onClick = { onAction("animated") })
        DropdownMenuItem(text = { Text("Exclude first/last pages of each folder…") }, onClick = { onAction("firstLast") })
        DropdownMenuItem(text = { Text("Exclude small files…") }, onClick = { onAction("small") })
        HorizontalDivider()
        DropdownMenuItem(text = { Text("Include all") }, onClick = { onAction("includeAll") })
        DropdownMenuItem(text = { Text("Invert selection") }, onClick = { onAction("invert") })
    }
}

@Composable
private fun FolderHeader(
    name: String,
    included: Int,
    total: Int,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleInclude: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight, if (expanded) "Collapse" else "Expand")
        Spacer(Modifier.width(4.dp))
        Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("$included / $total", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TriStateCheckbox(
            state = when (included) {
                total -> ToggleableState.On
                0 -> ToggleableState.Off
                else -> ToggleableState.Indeterminate
            },
            onClick = onToggleInclude,
        )
    }
}

@Composable
private fun Thumb(e: IndexedEntry, vm: MainViewModel, px: Int, modifier: Modifier) {
    var bmp by remember(e.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(e.id) { bmp = vm.thumbnail(e, px)?.asImageBitmap() }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) {
            Image(b, contentDescription = e.fileName, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
        } else if (!e.kind.isImage || e.width <= 0) {
            Text(
                e.fileName.substringAfterLast('.', "file").uppercase().take(5),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun IncludeBadge(excluded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onToggle, modifier = modifier.size(40.dp)) {
        Box(
            Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(if (excluded) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            if (excluded) Icon(Icons.Default.Clear, "Include", tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
            else Icon(Icons.Default.CheckCircle, "Exclude", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun EntryCell(
    e: IndexedEntry,
    excluded: Boolean,
    selected: Boolean,
    vm: MainViewModel,
    px: Int,
    onClick: () -> Unit,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .padding(3.dp)
            .aspectRatio(0.75f)
            .clip(shape)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .clickable(onClick = onClick),
    ) {
        Thumb(e, vm, px, Modifier.fillMaxSize().alpha(if (excluded) 0.35f else 1f))
        if (selected) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)))
        Text(
            e.fileName,
            color = Color.White,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 6.dp, vertical = 3.dp),
        )
        IncludeBadge(excluded, onToggle, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun EntryRow(
    e: IndexedEntry,
    excluded: Boolean,
    selected: Boolean,
    vm: MainViewModel,
    px: Int,
    onClick: () -> Unit,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(e, vm, px, Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(4.dp)).alpha(if (excluded) 0.35f else 1f))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(if (excluded) 0.5f else 1f)) {
            Text(e.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(e.info(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(checked = !excluded, onCheckedChange = { onToggle() })
    }
}

@Composable
private fun Viewer(entries: List<IndexedEntry>, start: Int, excluded: Set<Int>, vm: MainViewModel, onClose: () -> Unit) {
    if (entries.isEmpty()) return
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(color = Color.Black, contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
            val pager = rememberPagerState(initialPage = start.coerceIn(0, entries.lastIndex)) { entries.size }
            var zoomed by remember { mutableStateOf(false) }
            val screenPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
            HorizontalPager(
                state = pager,
                userScrollEnabled = !zoomed,
                key = { entries[it].id },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                ZoomableImage(entries[page], vm, screenPx) { z -> if (page == pager.currentPage) zoomed = z }
            }
            val current = entries[pager.currentPage]
            val isExcluded = current.id in excluded
            Box(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .statusBarsPadding()
                        .padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                    Text("${pager.currentPage + 1} / ${entries.size}", modifier = Modifier.weight(1f))
                }
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.6f))
                        .navigationBarsPadding()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(current.path, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(current.info(), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f))
                    Spacer(Modifier.height(4.dp))
                    if (isExcluded) {
                        Button(onClick = { vm.toggle(current.id) }, modifier = Modifier.fillMaxWidth()) { Text("Excluded · tap to include") }
                    } else {
                        FilledTonalButton(onClick = { vm.toggle(current.id) }, modifier = Modifier.fillMaxWidth()) { Text("Included · tap to exclude") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ZoomableImage(e: IndexedEntry, vm: MainViewModel, screenPx: Int, onZoom: (Boolean) -> Unit) {
    var bmp by remember(e.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(e.id) { bmp = vm.fullImage(e, screenPx)?.asImageBitmap() }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale > 1f) offset + pan * scale else Offset.Zero
        onZoom(scale > 1f)
    }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(e.id) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale > 1f) 1f else 2.5f
                    offset = Offset.Zero
                    onZoom(scale > 1f)
                })
            }
            .transformable(transform, canPan = { scale > 1f }),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        when {
            b != null -> Image(
                b,
                contentDescription = e.fileName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
            !e.kind.isImage || e.width <= 0 -> Text("No preview for this file", color = Color.White.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun FirstLastDialog(onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var first by remember { mutableStateOf("0") }
    var last by remember { mutableStateOf("1") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exclude pages in each folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Useful for credit and recruitment pages at the start or end of each chapter.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(first, { first = it.filter(Char::isDigit).take(3) }, label = { Text("First pages") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(last, { last = it.filter(Char::isDigit).take(3) }, label = { Text("Last pages") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(first.toIntOrNull() ?: 0, last.toIntOrNull() ?: 0) }) { Text("Exclude") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NumberDialog(title: String, label: String, initial: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var value by remember { mutableStateOf(initial.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value, { value = it.filter(Char::isDigit).take(6) }, label = { Text(label) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        },
        confirmButton = { TextButton(onClick = { onConfirm(value.toIntOrNull() ?: initial) }) { Text("Exclude") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
