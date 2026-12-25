package com.hmy0901.yuadl.updater

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

sealed class ApkVerifyResult {
    data class Valid(val packageName: String, val versionCode: Long, val signerSha256: String) : ApkVerifyResult()
    data class Invalid(val reason: String) : ApkVerifyResult()
}

sealed class InstallDispatchResult {
    data object DispatchedForUserConfirmation : InstallDispatchResult()
    data class Error(val reason: String) : InstallDispatchResult()
}

/**
 * Verifies Package ID, monotonic versionCode, and APK signing certificate consistency
 * against the currently installed YuaDL binary, then launches Android PackageInstaller
 * requiring standard system/user confirmation (no silent install claims).
 */
class AndroidApkInstaller(private val context: Context) {

    private fun locStr(resId: Int, vararg args: Any): String =
        ContextCompat.getContextForLanguage(context).getString(resId, *args)

    @Suppress("DEPRECATION")
    suspend fun verifyDownloadedApk(apkFile: File): ApkVerifyResult = withContext(Dispatchers.IO) {
        if (!apkFile.exists() || apkFile.length() < 1024L) {
            return@withContext ApkVerifyResult.Invalid(locStr(R.string.update_verify_corrupt))
        }

        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES

        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: return@withContext ApkVerifyResult.Invalid(locStr(R.string.update_verify_parse_failed))

        if (archiveInfo.packageName != BuildConfig.APPLICATION_ID) {
            return@withContext ApkVerifyResult.Invalid(locStr(R.string.update_verify_pkg_mismatch))
        }

        val apkVersionCode = archiveInfo.longVersionCode
        if (apkVersionCode <= BuildConfig.VERSION_CODE.toLong()) {
            return@withContext ApkVerifyResult.Invalid(locStr(R.string.update_verify_downgrade))
        }

        val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(context.packageName, flags)
        }

        val installedSigners = extractSignerDigests(installedInfo.signingInfo)
        val archiveSigners = extractSignerDigests(archiveInfo.signingInfo)
        if (installedSigners.isEmpty() || archiveSigners.isEmpty()) {
            return@withContext ApkVerifyResult.Invalid(locStr(R.string.update_verify_signer_missing))
        }
        val commonSigner = installedSigners.intersect(archiveSigners).firstOrNull()
            ?: return@withContext ApkVerifyResult.Invalid(locStr(R.string.update_verify_signer_mismatch))

        ApkVerifyResult.Valid(
            packageName = archiveInfo.packageName,
            versionCode = apkVersionCode,
            signerSha256 = commonSigner
        )
    }

    suspend fun installVerifiedApk(apkFile: File): InstallDispatchResult = withContext(Dispatchers.IO) {
        when (val verify = verifyDownloadedApk(apkFile)) {
            is ApkVerifyResult.Invalid -> return@withContext InstallDispatchResult.Error(verify.reason)
            is ApkVerifyResult.Valid -> Unit
        }

        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(BuildConfig.APPLICATION_ID)
                setSize(apkFile.length())
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("yuadl_update.apk", 0, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out, bufferSize = 65_536)
                    }
                    session.fsync(out)
                }

                val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
                    action = ACTION_INSTALL_RESULT
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(pendingIntent.intentSender)
            }
            InstallDispatchResult.DispatchedForUserConfirmation
        } catch (e: Exception) {
            InstallDispatchResult.Error(
                locStr(R.string.update_verify_installer_failed, e.message ?: "unknown")
            )
        }
    }

    private fun extractSignerDigests(signingInfo: android.content.pm.SigningInfo?): Set<String> {
        if (signingInfo == null) return emptySet()
        val sigs = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        } ?: return emptySet()

        return sigs.map { sig ->
            val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.hmy0901.yuadl.ACTION_INSTALL_RESULT"
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidApkInstaller.ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmIntent) }
            }
        }
    }
}
