package app.archivecompressor.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.archivecompressor.MainViewModel
import app.archivecompressor.UiState
import app.archivecompressor.android.Storage
import app.archivecompressor.core.GapColor
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.SortOrder
import app.archivecompressor.core.StripSplit
import app.archivecompressor.core.Preset
import app.archivecompressor.core.formatBytes
import kotlin.math.roundToInt

private val ARCHIVE_MIME_TYPES = arrayOf(
    "application/zip", "application/x-zip-compressed", "application/vnd.comicbook+zip", "application/x-cbz",
    "application/x-7z-compressed", "application/x-cb7",
    "application/vnd.rar", "application/x-rar-compressed", "application/vnd.comicbook-rar", "application/x-cbr",
    "application/octet-stream",
)

private val SIZE_OPTIONS = listOf(0, 2400, 2000, 1600, 1400, 1200, 1000)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::open) }
    val pick = { picker.launch(ARCHIVE_MIME_TYPES) }

    (state as? UiState.Review)?.takeIf { it.showContents }?.let {
        ContentsScreen(it, vm)
        return
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Archive Compressor") }) }) { padding ->
        Box(
            Modifier
                .padding(padding)
                .fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (val s = state) {
                    UiState.Home -> HomeScreen(pick)
                    is UiState.Preparing -> PreparingScreen(s)
                    is UiState.Review -> ReviewScreen(s, vm)
                    is UiState.Running -> RunningScreen(s, vm::cancelRunning)
                    is UiState.Done -> DoneScreen(s, onNext = { vm.reset(); pick() }, onClose = vm::reset)
                    is UiState.Failed -> FailedScreen(s, onRetry = { vm.reset(); pick() }, onClose = vm::reset)
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(pick: () -> Unit) {
    Spacer(Modifier.height(32.dp))
    Text("Shrink image archives", style = MaterialTheme.typography.headlineMedium)
    Text(
        "Open a ZIP, CBZ, 7z or RAR file. Its images are re-encoded to WebP or JPEG and saved as a new archive " +
            "in Downloads/${Storage.OUTPUT_FOLDER}. The original is not changed.",
        style = MaterialTheme.typography.bodyLarge,
    )
    Button(onClick = pick, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Icon(Icons.Default.Add, contentDescription = null)
        Spacer(Modifier.size(8.dp))
        Text("Open archive")
    }
    Text(
        "You can also use “Open with” or “Share” from a file manager.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PreparingScreen(s: UiState.Preparing) {
    Text(s.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(s.label)
    if (s.fraction != null) LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
    else LinearProgressIndicator(Modifier.fillMaxWidth())
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ReviewScreen(s: UiState.Review, vm: MainViewModel) {
    val ctx = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.start() }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.start() }
    val start = {
        when {
            Build.VERSION.SDK_INT >= 33 && !hasPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ->
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            Build.VERSION.SDK_INT < 29 && !hasPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) ->
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else -> vm.start()
        }
    }
    val sum = s.summary
    val opts = s.options

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${s.type.label} · ${formatBytes(s.archiveBytes)} · ${sum.fileCount} files", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (sum.imageCounts.isNotEmpty()) Text(sum.imageCounts.entries.joinToString(" · ") { "${it.key} ${it.value}" })
            val notes = buildList {
                if ((sum.imageCounts["GIF"] ?: 0) + (sum.imageCounts["Animated WebP"] ?: 0) > 0) add("Animated images are copied unchanged")
                if (s.junkCount > 0) add("${s.junkCount} system files (__MACOSX, .DS_Store) will be removed")
            }
            notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    // Contents: opens the browser where files can be excluded.
    Card(onClick = { vm.showContents(true) }, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Contents", style = MaterialTheme.typography.titleSmall)
                val excludedCount = sum.fileCount - sum.includedCount
                Text(
                    if (excludedCount == 0) "All ${sum.fileCount} files included"
                    else "${sum.includedCount} of ${sum.fileCount} included · $excludedCount excluded (${formatBytes(sum.excludedBytes)})",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("Review", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
        }
    }

    if (sum.convertibleCount == 0) {
        Text(
            if (sum.includedCount == 0) "All files are excluded."
            else "No JPEG, PNG, WebP, BMP, HEIF or AVIF images are included, so there is nothing to convert.",
            color = MaterialTheme.colorScheme.error,
        )
    } else {
        EstimateCard(s)
    }

    // Output layout and order.
    Text("Layout", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Choice("Pages", !opts.strip) { vm.updateOptions { it.copy(strip = false) } }
        Choice("Long strip", opts.strip) { vm.updateOptions { it.copy(strip = true) } }
    }
    Hint(
        if (opts.strip) "Pages are joined top to bottom into tall images, webtoon style. Pages are never cut except ones taller than the height limit."
        else "One image per page, like the original."
    )

    Text("Order", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SortOrder.entries.forEach { o -> Choice(o.label, opts.order == o) { vm.updateOptions { it.copy(order = o) } } }
    }
    if (!opts.strip) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Renumber files (0001, 0002…)")
                Hint("Every reader then shows pages in this order. Folder names are kept.")
            }
            Switch(checked = opts.renumber, onCheckedChange = { v -> vm.updateOptions { it.copy(renumber = v) } })
        }
    } else {
        StripOptions(s, vm)
    }

    Text("Quality preset", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Preset.entries.forEach { p ->
            FilterChip(
                selected = s.preset == p,
                onClick = { vm.selectPreset(p) },
                label = { Text(p.label) },
                leadingIcon = if (s.preset == p) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null,
            )
        }
    }
    Hint(s.preset.description)

    var advanced by rememberSaveable { mutableStateOf(false) }
    if (s.preset != Preset.CUSTOM) {
        TextButton(onClick = { advanced = !advanced }) {
            Text(if (advanced) "Hide advanced" else "Advanced")
            Icon(if (advanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
        }
    }
    AnimatedVisibility(advanced || s.preset == Preset.CUSTOM) {
        AdvancedSettings(s, vm)
    }

    Button(onClick = start, enabled = sum.convertibleCount > 0, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Text(if (opts.strip) "Make strips from ${sum.convertibleCount} pages" else "Compress ${sum.convertibleCount} images")
    }
    OutlinedButton(onClick = vm::reset, modifier = Modifier.fillMaxWidth()) { Text("Choose another archive") }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (selected) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null,
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val STRIP_WIDTHS = listOf(0, 1600, 1200, 1080, 800)
private val STRIP_GAPS = listOf(0, 8, 16, 32)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StripOptions(s: UiState.Review, vm: MainViewModel) {
    val opts = s.options
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Width", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                STRIP_WIDTHS.forEach { w ->
                    Choice(if (w == 0) "Auto" else "$w px", opts.stripWidth == w) { vm.updateOptions { it.copy(stripWidth = w) } }
                }
            }
            if (opts.stripWidth == 0) Hint("Auto uses the most common page width, limited by the maximum size in Advanced.")
            Text("Split", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StripSplit.entries.forEach { sp -> Choice(sp.label, opts.split == sp) { vm.updateOptions { it.copy(split = sp) } } }
            }
            Hint(
                if (opts.split == StripSplit.PER_FOLDER) "Each folder (chapter) gets its own strip, split into images at the height limit."
                else "All pages form one strip, split into images only at the height limit."
            )
            Text("Gap between pages", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                STRIP_GAPS.forEach { g -> Choice("$g px", opts.gap == g) { vm.updateOptions { it.copy(gap = g) } } }
            }
            if (opts.gap > 0) {
                Text("Gap colour", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GapColor.entries.forEach { c -> Choice(c.label, opts.gapColor == c) { vm.updateOptions { it.copy(gapColor = c) } } }
                }
            }
            s.stripInfo?.let {
                HorizontalDivider()
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun EstimateCard(s: UiState.Review) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Estimated result", style = MaterialTheme.typography.labelLarge)
                val est = s.estimate
                if (est == null) {
                    Text(if (s.estimating) "Measuring a few sample images…" else "No estimate available", style = MaterialTheme.typography.bodyLarge)
                } else {
                    val pct = if (s.archiveBytes > 0) ((1 - est.toDouble() / s.archiveBytes) * 100).roundToInt() else 0
                    Text(
                        "${formatBytes(s.archiveBytes)} → ~${formatBytes(est)}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(if (pct > 0) "about $pct% smaller" else "little or no saving with these settings", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (s.estimating) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedSettings(s: UiState.Review, vm: MainViewModel) {
    val cur = s.settings
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Format", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutputFormat.entries.forEach { f ->
                FilterChip(selected = cur.format == f, onClick = { vm.updateCustom { it.copy(format = f) } }, label = { Text(f.label) })
            }
        }
        Text(
            if (cur.format == OutputFormat.WEBP) "Smaller files. Supported by most comic readers and browsers."
            else "Larger files. Opens everywhere. Transparent areas become white.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Local slider state so dragging doesn't re-run the estimate on every step.
        var quality by remember(cur.quality) { mutableStateOf(cur.quality.toFloat()) }
        Text("Quality: ${quality.roundToInt()}", style = MaterialTheme.typography.titleSmall)
        Slider(
            value = quality,
            onValueChange = { quality = it },
            onValueChangeFinished = { vm.updateCustom { it.copy(quality = quality.roundToInt()) } },
            valueRange = 40f..95f,
            steps = 10,
        )

        Text("Maximum size (shorter edge)", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SIZE_OPTIONS.forEach { px ->
                FilterChip(
                    selected = cur.maxShortEdge == px,
                    onClick = { vm.updateCustom { it.copy(maxShortEdge = px) } },
                    label = { Text(if (px == 0) "Original" else "$px px") },
                )
            }
        }
        Text(
            "Limits the shorter side, so long vertical strips keep a readable width. Images are never enlarged.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "An image is kept as-is if re-encoding saves less than ${cur.minSavingsPercent}%.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RunningScreen(s: UiState.Running, onCancel: () -> Unit) {
    Text(s.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val p = s.progress
    if (p == null) {
        Text("Starting…")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(progress = { p.done.toFloat() / p.total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
        Text("${p.done} of ${p.total} files", style = MaterialTheme.typography.titleMedium)
        Text("${formatBytes(p.bytesIn)} → ${formatBytes(p.bytesOut)} so far")
        Text(p.current, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(
        "You can leave the app. Progress is shown in the notification.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
}

@Composable
private fun DoneScreen(s: UiState.Done, onNext: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val pct = if (s.inSize > 0) ((1 - s.outSize.toDouble() / s.inSize) * 100).roundToInt() else 0
    Text(if (pct > 0) "$pct% smaller" else "Done", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
    Text("${formatBytes(s.inSize)} → ${formatBytes(s.outSize)}", style = MaterialTheme.typography.titleLarge)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val r = s.report
            StatRow("Strip images written", r.strips)
            StatRow(if (r.strips > 0) "Pages stitched" else "Images converted", r.converted)
            StatRow("Kept original (would not shrink)", r.keptNotSmaller)
            StatRow("Animated images copied", r.copiedAnimated)
            StatRow("Other files copied", r.copiedOther)
            StatRow("Couldn't decode (copied)", r.failed)
            StatRow("Files you excluded", r.excluded)
            StatRow("System files removed", r.junkRemoved)
            HorizontalDivider()
            Text("Saved to ${s.location}", style = MaterialTheme.typography.bodyMedium)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { openFile(ctx, s.uri, s.outName) }, modifier = Modifier.weight(1f)) { Text("Open") }
        OutlinedButton(onClick = { shareFile(ctx, s.uri, s.outName) }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text("Share")
        }
    }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Compress another") }
    TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
}

@Composable
private fun StatRow(label: String, value: Int) {
    if (value == 0) return
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(value.toString(), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FailedScreen(s: UiState.Failed, onRetry: () -> Unit, onClose: () -> Unit) {
    Spacer(Modifier.height(24.dp))
    Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(40.dp))
    Text(s.message, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Start)
    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Choose another archive") }
    TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Back") }
}

private fun hasPermission(ctx: Context, permission: String) =
    androidx.core.content.ContextCompat.checkSelfPermission(ctx, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

private fun openFile(ctx: Context, uri: Uri, name: String) {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, Storage.shareMime(name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        ctx.startActivity(Intent.createChooser(intent, "Open with"))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(ctx, "No app can open this file", Toast.LENGTH_SHORT).show()
    }
}

private fun shareFile(ctx: Context, uri: Uri, name: String) {
    val intent = Intent(Intent.ACTION_SEND).setType(Storage.shareMime(name))
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(intent, "Share"))
}
