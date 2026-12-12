package com.example.update

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Checks the stable GitHub APK release and offers an in-place package update.
 * Android's installer performs the update; JARVIS never attempts to replace its
 * own APK or bypass the user's install confirmation.
 */
object NativeAppUpdater {
    private const val RELEASE_API =
        "https://api.github.com/repos/suyogpawate-lab/jarvis/releases/tags/android-latest"
    private const val APK_NAME = "JARVIS.apk"
    private const val PREFS = "jarvis_update_state"
    private const val KEY_ASSET_UPDATED = "asset_updated_at"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.MINUTES)
        .build()

    fun check(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        thread(name = "jarvis-update-check") {
            runCatching {
                val request = Request.Builder()
                    .url(RELEASE_API)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "JARVIS-Android")
                    .build()
                client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "Release check failed: HTTP ${response.code}" }
                    JSONObject(response.body?.string().orEmpty())
                }
            }.onSuccess { release ->
                val asset = release.optJSONArray("assets")
                    ?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
                    ?.firstOrNull { it.optString("name") == APK_NAME }
                    ?: return@onSuccess
                val updatedAt = asset.optString("updated_at")
                val releaseNotes = release.optString("body")
                val remoteVersion = Regex("""(?i)versionCode\\s*:\\s*(\\d+)""")
                    .find(releaseNotes)?.groupValues?.getOrNull(1)?.toLongOrNull()
                    ?: return@onSuccess
                val prefs = activity.getSharedPreferences(PREFS, 0)
                if (remoteVersion <= BuildConfig.VERSION_CODE.toLong()) {
                    prefs.edit().putString(KEY_ASSET_UPDATED, updatedAt).apply()
                    return@onSuccess
                }
                val savedAt = prefs.getString(KEY_ASSET_UPDATED, null)
                if (updatedAt.isBlank() || updatedAt == savedAt) return@onSuccess

                val downloadUrl = asset.optString("browser_download_url")
                if (!downloadUrl.startsWith("https://github.com/")) return@onSuccess
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("JARVIS update available")
                        .setMessage("A newer Android build is available. Download and install it? Your settings, memories, chat history and local documents are kept when Android updates the existing app.")
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Update") { _, _ ->
                            downloadAndInstall(activity, downloadUrl, updatedAt)
                        }
                        .show()
                }
            }.onFailure {
                // Update checks are best-effort and must never block app startup.
            }
        }
    }

    private fun downloadAndInstall(activity: Activity, url: String, updatedAt: String) {
        Toast.makeText(activity, "Downloading JARVIS update…", Toast.LENGTH_LONG).show()
        thread(name = "jarvis-apk-download") {
            val result = runCatching {
                val request = Request.Builder().url(url)
                    .header("User-Agent", "JARVIS-Android").build()
                client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "APK download failed: HTTP ${response.code}" }
                    val body = requireNotNull(response.body) { "Empty APK response" }
                    check(body.contentLength() in 1..(250L * 1024L * 1024L)) { "Unexpected APK size" }
                    val folder = File(activity.cacheDir, "updates").apply { mkdirs() }
                    val temp = File(folder, "JARVIS.apk.part")
                    val apk = File(folder, APK_NAME)
                    body.byteStream().use { input ->
                        FileOutputStream(temp).use { output -> input.copyTo(output) }
                    }
                    check(temp.length() > 1_000_000L) { "Downloaded APK is incomplete" }
                    check(temp.renameTo(apk)) { "Could not finalize APK download" }
                    val info = if (Build.VERSION.SDK_INT >= 33) {
                        activity.packageManager.getPackageArchiveInfo(
                            apk.absolutePath,
                            android.content.pm.PackageManager.PackageInfoFlags.of(0)
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        activity.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                    }
                    check(info?.packageName == activity.packageName) { "APK package identity does not match" }
                    val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
                        @Suppress("DEPRECATION")
                        info.versionCode.toLong()
                    }
                    check(version > BuildConfig.VERSION_CODE.toLong()) { "No newer app version in this release" }
                    apk
                }
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { apk ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !activity.packageManager.canRequestPackageInstalls()
                    ) {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                        activity.startActivity(intent)
                        Toast.makeText(activity, "Allow JARVIS to install updates, then tap Update again.", Toast.LENGTH_LONG).show()
                        return@onSuccess
                    }
                    val uri = FileProvider.getUriForFile(
                        activity,
                        "${activity.packageName}.fileprovider",
                        apk
                    )
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.getSharedPreferences(PREFS, 0).edit()
                        .putString(KEY_ASSET_UPDATED, updatedAt).apply()
                    activity.startActivity(install)
                }.onFailure {
                    Toast.makeText(activity, "Update not installed: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
