package app.archivecompressor.android

import android.content.Context
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.GapColor
import app.archivecompressor.core.OutputOptions
import app.archivecompressor.core.SortOrder
import app.archivecompressor.core.StripSplit
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.Preset

class SettingsStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var preset: Preset
        get() = runCatching { Preset.valueOf(prefs.getString("preset", null)!!) }.getOrDefault(Preset.BALANCED)
        set(v) = prefs.edit().putString("preset", v.name).apply()

    var custom: CompressionSettings
        get() = CompressionSettings(
            format = runCatching { OutputFormat.valueOf(prefs.getString("format", null)!!) }.getOrDefault(OutputFormat.WEBP),
            quality = prefs.getInt("quality", 80),
            maxShortEdge = prefs.getInt("maxShortEdge", 2000),
        )
        set(v) = prefs.edit()
            .putString("format", v.format.name)
            .putInt("quality", v.quality)
            .putInt("maxShortEdge", v.maxShortEdge)
            .apply()

    var options: OutputOptions
        get() = OutputOptions(
            strip = prefs.getBoolean("strip", false),
            order = runCatching { SortOrder.valueOf(prefs.getString("order", null)!!) }.getOrDefault(SortOrder.NATURAL),
            renumber = prefs.getBoolean("renumber", true),
            stripWidth = prefs.getInt("stripWidth", 0),
            split = runCatching { StripSplit.valueOf(prefs.getString("split", null)!!) }.getOrDefault(StripSplit.PER_FOLDER),
            gap = prefs.getInt("gap", 0),
            gapColor = runCatching { GapColor.valueOf(prefs.getString("gapColor", null)!!) }.getOrDefault(GapColor.WHITE),
        )
        set(v) = prefs.edit()
            .putBoolean("strip", v.strip)
            .putString("order", v.order.name)
            .putBoolean("renumber", v.renumber)
            .putInt("stripWidth", v.stripWidth)
            .putString("split", v.split.name)
            .putInt("gap", v.gap)
            .putString("gapColor", v.gapColor.name)
            .apply()
}
