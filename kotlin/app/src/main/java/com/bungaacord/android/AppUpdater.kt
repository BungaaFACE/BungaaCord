package com.bungaacord.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.util.concurrent.TimeUnit

data class AppUpdate(
    val version: String,
    val apkUrl: String,
)

class AppUpdater(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun findAvailableUpdate(currentVersion: String): AppUpdate? {
        val request = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "BungaaCord-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Не удалось проверить обновления")
            }
            val body = response.body?.string().orEmpty()
            val releases = JSONArray(body)
            var best: AppUpdate? = null
            for (index in 0 until releases.length()) {
                val release = releases.optJSONObject(index) ?: continue
                if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
                val version = normalizeVersion(release.optString("tag_name"))
                    ?: normalizeVersion(release.optString("name"))
                    ?: continue
                val apkUrl = findApkUrl(release.optJSONArray("assets")) ?: continue
                if (compareVersions(version, currentVersion) <= 0) continue
                if (best == null || compareVersions(version, best.version) > 0) {
                    best = AppUpdate(version, apkUrl)
                }
            }
            return best
        }
    }

    fun downloadApk(update: AppUpdate, onProgress: (Int) -> Unit): File {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(directory, "bungaacord-update.apk")
        val request = Request.Builder()
            .url(update.apkUrl)
            .header("User-Agent", "BungaaCord-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Не удалось скачать обновление")
            }
            val body = response.body ?: throw IllegalStateException("Пустой файл обновления")
            val total = body.contentLength()
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
        }
        onProgress(100)
        return target
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun installPermissionIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun installApk(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    companion object {
        private const val RELEASES_URL =
            "https://api.github.com/repos/BungaaFACE/BungaaCord/releases?per_page=50"

        fun normalizeVersion(raw: String?): String? {
            val value = raw?.trim().orEmpty()
            val match = Regex("""m\d+\.\d+\.\d+""", RegexOption.IGNORE_CASE).find(value) ?: return null
            return match.value.lowercase()
        }

        fun compareVersions(left: String, right: String): Int {
            val leftParts = versionParts(left)
            val rightParts = versionParts(right)
            for (index in 0 until 3) {
                val diff = leftParts[index] - rightParts[index]
                if (diff != 0) return diff
            }
            return 0
        }

        private fun versionParts(version: String): List<Int> {
            val normalized = normalizeVersion(version) ?: return listOf(0, 0, 0)
            return normalized.removePrefix("m").split('.').map { it.toIntOrNull() ?: 0 }
        }

        private fun findApkUrl(assets: JSONArray?): String? {
            if (assets == null) return null
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    return asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                }
            }
            return null
        }
    }
}
