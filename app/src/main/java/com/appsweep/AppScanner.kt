package com.appsweep

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process

data class AppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    /** Declared category title, or null when the app declares none. */
    val categoryTitle: String?,
    val isGame: Boolean,
    val appBytes: Long,
    val dataBytes: Long,
    val cacheBytes: Long,
    /** Size could not be read (no usage access, or the query failed). */
    val sizeKnown: Boolean,
    /** Last time the app was on screen; 0 when no usage is recorded. */
    val lastUsed: Long,
    val foregroundMillis: Long,
    val firstInstallTime: Long,
    val installer: String?,
    /** Purchases matched from an imported Takeout export; null when none. */
    val paid: PaidInfo? = null,
) {
    val totalBytes: Long get() = appBytes + dataBytes + cacheBytes
    val fromPlayStore: Boolean get() = installer == PLAY_STORE
    val isUncategorized: Boolean get() = !isGame && categoryTitle == null

    companion object {
        const val PLAY_STORE = "com.android.vending"
    }
}

data class ScanResult(
    val apps: List<AppEntry>,
    val hasUsageAccess: Boolean,
    /** Oldest timestamp the usage data covers; 0 when unknown. */
    val usageDataSince: Long,
)

class AppScanner(private val context: Context) {
    private val pm = context.packageManager

    fun hasUsageAccess(): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
        }
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    fun scan(): ScanResult {
        val usageAccess = hasUsageAccess()
        val usage = if (usageAccess) loadUsage() else UsageSummary(emptyMap(), 0)
        val storage = context.getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()

        val apps = installedPackages()
            .filter { it.packageName != context.packageName }
            .mapNotNull { info ->
                val ai = info.applicationInfo ?: return@mapNotNull null
                val isSystem = ai.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

                @Suppress("DEPRECATION")
                val legacyGameFlag = ai.flags and ApplicationInfo.FLAG_IS_GAME != 0
                val isGame = ai.category == ApplicationInfo.CATEGORY_GAME || legacyGameFlag
                val categoryTitle = ApplicationInfo.getCategoryTitle(context, ai.category)?.toString()
                    ?: if (isGame) "Game" else null

                var appBytes = 0L
                var dataBytes = 0L
                var cacheBytes = 0L
                var sizeKnown = false
                if (usageAccess) {
                    try {
                        val stats = storage.queryStatsForPackage(ai.storageUuid, info.packageName, user)
                        appBytes = stats.appBytes
                        cacheBytes = stats.cacheBytes
                        // dataBytes includes cache; split them so the total is not double-counted.
                        dataBytes = (stats.dataBytes - stats.cacheBytes).coerceAtLeast(0)
                        sizeKnown = true
                    } catch (_: Exception) {
                        // Package vanished mid-scan or the storage volume is unavailable.
                    }
                }

                val u = usage.byPackage[info.packageName]
                AppEntry(
                    packageName = info.packageName,
                    label = ai.loadLabel(pm).toString(),
                    isSystem = isSystem,
                    categoryTitle = categoryTitle,
                    isGame = isGame,
                    appBytes = appBytes,
                    dataBytes = dataBytes,
                    cacheBytes = cacheBytes,
                    sizeKnown = sizeKnown,
                    lastUsed = u?.lastUsed ?: 0L,
                    foregroundMillis = u?.foregroundMillis ?: 0L,
                    firstInstallTime = info.firstInstallTime,
                    installer = installerOf(info.packageName),
                )
            }
        return ScanResult(apps, usageAccess, usage.since)
    }

    fun isInstalled(packageName: String): Boolean = try {
        pm.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun installedPackages(): List<PackageInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }

    private fun installerOf(packageName: String): String? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val src = pm.getInstallSourceInfo(packageName)
            src.installingPackageName ?: src.initiatingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(packageName)
        }
    } catch (_: Exception) {
        null
    }

    private class PackageUsage(var lastUsed: Long, var foregroundMillis: Long)
    private class UsageSummary(val byPackage: Map<String, PackageUsage>, val since: Long)

    /**
     * Android keeps yearly buckets for roughly two years, so this covers about that long.
     * Older usage, or usage before a reset or device migration, is not available.
     */
    private fun loadUsage(): UsageSummary {
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val stats: List<UsageStats> =
            usm.queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, 0, now) ?: emptyList()

        val byPackage = HashMap<String, PackageUsage>()
        var since = Long.MAX_VALUE
        for (s in stats) {
            if (s.firstTimeStamp in 1 until since) since = s.firstTimeStamp
            val last = lastSeen(s)
            val fg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                maxOf(s.totalTimeInForeground, s.totalTimeVisible)
            } else {
                s.totalTimeInForeground
            }
            val entry = byPackage.getOrPut(s.packageName) { PackageUsage(0, 0) }
            if (last > entry.lastUsed) entry.lastUsed = last
            entry.foregroundMillis += fg
        }
        // lastTimeUsed is also bumped by background events; an app never shown on screen
        // is reported as unused.
        byPackage.values.forEach { if (it.foregroundMillis == 0L) it.lastUsed = 0 }
        return UsageSummary(byPackage, if (since == Long.MAX_VALUE) 0 else since)
    }

    private fun lastSeen(s: UsageStats): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && s.lastTimeVisible > 0) {
            return s.lastTimeVisible
        }
        return if (s.totalTimeInForeground > 0) s.lastTimeUsed else 0
    }
}
