package app.archivecompressor.android

import android.content.Context
import app.archivecompressor.core.CompressionSettings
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
}
