package com.terbet.core.background

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.terbet.core.model.SystemHealthSnapshot
import java.util.Locale

class SystemHealthManager(private val context: Context) {

    fun checkHealth(): SystemHealthSnapshot {
        val ignoringBattery = runCatching {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

        val hasNotifPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else {
            true
        }

        val networkConnected = isNetworkValidated()
        val serviceRunning = runCatching {
            BotServiceStateHolder.snapshot.value.isRunning
        }.getOrDefault(false)
        val manufacturer = runCatching { Build.MANUFACTURER.orEmpty() }.getOrDefault("")
        val (oemTitle, oemSteps) = resolveOemGuidance(manufacturer)

        return SystemHealthSnapshot(
            isIgnoringBatteryOptimizations = ignoringBattery,
            hasNotificationPermission = hasNotifPerm,
            isForegroundServiceRunning = serviceRunning,
            isNetworkConnected = networkConnected,
            deviceManufacturer = manufacturer.ifBlank { "Android" },
            oemGuidanceTitle = oemTitle,
            oemGuidanceSteps = oemSteps
        )
    }

    @SuppressLint("BatteryLife")
    fun buildBatteryWhitelistIntent(): Intent {
        return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildOemAutoStartIntent(): Intent {
        val mfg = Build.MANUFACTURER.orEmpty().uppercase(Locale.US)
        val candidates = when {
            mfg.contains("TECNO") || mfg.contains("INFINIX") || mfg.contains("ITEL") -> listOf(
                ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
            )
            mfg.contains("XIAOMI") || mfg.contains("REDMI") || mfg.contains("POCO") -> listOf(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            )
            mfg.contains("SAMSUNG") -> listOf(
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
            )
            mfg.contains("OPPO") || mfg.contains("REALME") || mfg.contains("ONEPLUS") -> listOf(
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")
            )
            else -> emptyList()
        }

        val pm = context.packageManager
        for (component in candidates) {
            val intent = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null) {
                return intent
            }
        }

        // Safe fallback to App Info screen if OEM renamed Activity class
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun isNetworkValidated(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    private fun resolveOemGuidance(rawManufacturer: String): Pair<String, List<String>> {
        val mfg = rawManufacturer.uppercase(Locale.US)
        return when {
            mfg.contains("TECNO") || mfg.contains("INFINIX") || mfg.contains("ITEL") -> {
                "Tecno / Infinix / Itel (HiOS & XOS)" to listOf(
                    "Open Phone Master → Auto-start Management → Enable TerBet.",
                    "Open Battery Lab → App Power Consumption → Set TerBet to Don't Optimize.",
                    "Open Recent Apps → Pull down on TerBet card to lock it in memory."
                )
            }
            mfg.contains("XIAOMI") || mfg.contains("REDMI") || mfg.contains("POCO") -> {
                "Xiaomi / Redmi / Poco (MIUI & HyperOS)" to listOf(
                    "App Info → Enable Autostart.",
                    "Battery Saver → Choose 'No restrictions'.",
                    "Recent Apps → Long press TerBet → Tap the Padlock icon."
                )
            }
            mfg.contains("SAMSUNG") -> {
                "Samsung Galaxy (One UI)" to listOf(
                    "App Info → Battery → Select 'Unrestricted'.",
                    "Device Care → Battery → Background usage limits → Add TerBet to 'Never sleeping apps'."
                )
            }
            mfg.contains("OPPO") || mfg.contains("REALME") || mfg.contains("ONEPLUS") -> {
                "Oppo / Realme / OnePlus (ColorOS / OxygenOS)" to listOf(
                    "App Info → Battery Usage → Enable 'Allow background activity'.",
                    "Enable 'Allow auto-launch' so watchdog recovery succeeds."
                )
            }
            else -> {
                "Standard Android Anti-Kill Setup" to listOf(
                    "Tap 'Request Battery Whitelist' to set TerBet to Unrestricted.",
                    "Ensure TerBet Notifications are allowed so the persistent Foreground Service stays active."
                )
            }
        }
    }
}
