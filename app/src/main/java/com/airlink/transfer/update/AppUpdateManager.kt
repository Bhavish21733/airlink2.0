package com.airlink.transfer.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.airlink.transfer.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class AppUpdateState(
    val isChecking: Boolean = false,
    val updateAvailable: Boolean = false,
    val latestBuild: Int = BuildConfig.VERSION_CODE,
    val latestVersionName: String = BuildConfig.VERSION_NAME,
    val releaseNotes: String = "",
    val downloadUrl: String = "",
    val isDownloading: Boolean = false,
    val downloadProgress: Int = 0,
    val statusMessage: String = "",
    val errorMessage: String = ""
)

object AppUpdateManager {
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/Bhavish21733/airlink2.0/releases/latest"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow(AppUpdateState())
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    fun checkForUpdates(silent: Boolean = false) {
        if (_state.value.isChecking || _state.value.isDownloading) return
        scope.launch {
            _state.update {
                it.copy(
                    isChecking = true,
                    errorMessage = "",
                    statusMessage = if (silent) it.statusMessage else "Checking GitHub for latest build..."
                )
            }
            val req = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AirLink-Android/${BuildConfig.VERSION_NAME}")
                .build()

            runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        JSONObject(resp.body?.string().orEmpty())
                    } else {
                        // Fallback to github.com/releases/latest redirect (no 60/hr API rate limit)
                        val webReq = Request.Builder()
                            .url("https://github.com/Bhavish21733/airlink2.0/releases/latest")
                            .header("User-Agent", "AirLink-Android/${BuildConfig.VERSION_NAME}")
                            .build()
                        client.newCall(webReq).execute().use { webResp ->
                            val finalUrl = webResp.request.url.toString()
                            val tag = finalUrl.substringAfterLast("/tag/", "")
                            if (!webResp.isSuccessful || tag.isBlank()) {
                                error("Update check failed (${resp.code})")
                            }
                            JSONObject().apply {
                                put("tag_name", tag)
                                put("name", "AirLink $tag")
                                put("body", "Latest AirLink sideload release")
                                put(
                                    "assets",
                                    org.json.JSONArray().put(
                                        JSONObject().apply {
                                            put("name", "AirLink-sideload-release.apk")
                                            put(
                                                "browser_download_url",
                                                "https://github.com/Bhavish21733/airlink2.0/releases/download/$tag/AirLink-sideload-release.apk"
                                            )
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
            }.onSuccess { json ->
                val tag = json.optString("tag_name", "")
                val remoteBuild = Regex("(\\d+)").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val releaseName = json.optString("name", tag).ifBlank { tag }
                val notes = json.optString("body", "").take(240)
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val name = a.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url", "")
                            if (name.contains("sideload-release", ignoreCase = true)) break
                        }
                    }
                }
                val hasUpdate = remoteBuild > BuildConfig.VERSION_CODE && apkUrl.isNotBlank()
                _state.update {
                    it.copy(
                        isChecking = false,
                        updateAvailable = hasUpdate,
                        latestBuild = remoteBuild.coerceAtLeast(BuildConfig.VERSION_CODE),
                        latestVersionName = releaseName.ifBlank { "Build $remoteBuild" },
                        releaseNotes = notes,
                        downloadUrl = apkUrl,
                        statusMessage = when {
                            hasUpdate -> "New update ready: $releaseName"
                            silent -> ""
                            else -> "You are on the latest build (V${BuildConfig.VERSION_NAME})."
                        }
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isChecking = false,
                        errorMessage = if (silent) "" else (err.message ?: "Unable to check updates")
                    )
                }
            }
        }
    }

    fun downloadAndInstall(context: Context) {
        val url = _state.value.downloadUrl
        if (url.isBlank() || _state.value.isDownloading) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            _state.update {
                it.copy(
                    statusMessage = "Allow 'Install unknown apps' for AirLink, then tap Update again."
                )
            }
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return
        }

        scope.launch {
            _state.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = 0,
                    errorMessage = "",
                    statusMessage = "Downloading latest APK..."
                )
            }
            val outDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(outDir, "AirLink-update.apk")

            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "AirLink-Android/${BuildConfig.VERSION_NAME}")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Download failed (${resp.code})")
                    val body = resp.body ?: error("Empty APK response")
                    val total = body.contentLength()
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPct = -1
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0) {
                                    val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        _state.update { st -> st.copy(downloadProgress = pct) }
                                    }
                                }
                            }
                        }
                    }
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }.onSuccess {
                _state.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 100,
                        statusMessage = "Installer opened — tap Install to update."
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isDownloading = false,
                        errorMessage = err.message ?: "Download failed"
                    )
                }
            }
        }
    }
}
