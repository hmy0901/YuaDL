package com.hmy0901.yuadl.service

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BackgroundLifecycleEvent(
    val monotonicMs: Long,
    val wallEpochMs: Long,
    val event: String,
    val detail: String = ""
)

data class BackgroundSystemSnapshot(
    val device: String = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim(),
    val apiLevel: Int = Build.VERSION.SDK_INT,
    val appVersion: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
    val isSamsungDevice: Boolean = Build.MANUFACTURER.orEmpty().equals("samsung", ignoreCase = true),
    val screenInteractive: Boolean = true,
    val deviceIdleDoze: Boolean = false,
    val powerSaveMode: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
    val isBackgroundRestricted: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val networkConnected: Boolean = false,
    val networkValidated: Boolean = false,
    val networkUnmetered: Boolean = false,
    val networkTransport: String = "NONE"
) {
    fun toSanitizedDiagnosticLine(): String = DiagnosticsSanitizer.sanitize(
        "device=$device(API $apiLevel) app=$appVersion " +
            "screenInteractive=$screenInteractive doze=$deviceIdleDoze powerSave=$powerSaveMode " +
            "ignoringBatteryOpt=$ignoringBatteryOptimizations bgRestricted=$isBackgroundRestricted " +
            "notifEnabled=$notificationsEnabled net=${networkTransport}(conn=$networkConnected,val=$networkValidated,unmetered=$networkUnmetered)"
    )
}

/**
 * Privacy-sanitized background & screen-off lifecycle observer using exclusively public Android APIs.
 * Records monotonic-clock events without collecting personal data, cookies, tokens, or signed URLs.
 */
object BackgroundHealthDiagnostics {
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_EVENTS_PER_TASK = 24

    fun collectSnapshot(context: Context): BackgroundSystemSnapshot {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        val screenInteractive = runCatching { pm?.isInteractive ?: true }.getOrDefault(true)
        val deviceIdleDoze = runCatching { pm?.isDeviceIdleMode ?: false }.getOrDefault(false)
        val powerSaveMode = runCatching { pm?.isPowerSaveMode ?: false }.getOrDefault(false)
        val ignoringOpt = runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false }.getOrDefault(false)
        val bgRestricted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) am?.isBackgroundRestricted ?: false else false
        }.getOrDefault(false)
        val notifEnabled = runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)

        var connected = false
        var validated = false
        var unmetered = false
        var transport = "NONE"
        runCatching {
            val active = cm?.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            if (caps != null) {
                connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                transport = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                    else -> "OTHER"
                }
            }
        }

        return BackgroundSystemSnapshot(
            screenInteractive = screenInteractive,
            deviceIdleDoze = deviceIdleDoze,
            powerSaveMode = powerSaveMode,
            ignoringBatteryOptimizations = ignoringOpt,
            isBackgroundRestricted = bgRestricted,
            notificationsEnabled = notifEnabled,
            networkConnected = connected,
            networkValidated = validated,
            networkUnmetered = unmetered,
            networkTransport = transport
        )
    }

    fun appendEventJson(existingJson: String?, event: String, detail: String = ""): String {
        val list = decodeEvents(existingJson).toMutableList()
        val sanitizedDetail = DiagnosticsSanitizer.sanitize(detail).take(220)
        list += BackgroundLifecycleEvent(
            monotonicMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.nanoTime() / 1_000_000L),
            wallEpochMs = System.currentTimeMillis(),
            event = event,
            detail = sanitizedDetail
        )
        val trimmed = if (list.size > MAX_EVENTS_PER_TASK) list.takeLast(MAX_EVENTS_PER_TASK) else list
        return json.encodeToString(trimmed)
    }

    fun decodeEvents(rawJson: String?): List<BackgroundLifecycleEvent> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<BackgroundLifecycleEvent>>(rawJson) }.getOrDefault(emptyList())
    }

    fun formatEventsBlock(rawJson: String?): String {
        val events = decodeEvents(rawJson)
        if (events.isEmpty()) return ""
        return buildString {
            appendLine("--- Background & Lifecycle Trail (Monotonic ms) ---")
            events.forEach { ev ->
                appendLine("+${ev.monotonicMs}ms [${ev.event}] ${ev.detail}".trimEnd())
            }
        }
    }
}
