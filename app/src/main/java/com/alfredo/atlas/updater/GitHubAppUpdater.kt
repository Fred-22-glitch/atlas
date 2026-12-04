package com.alfredo.atlas.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: GitHubReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

class GitHubAppUpdater(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getRepository(): String {
        return prefs.getString(KEY_REPOSITORY, DEFAULT_REPOSITORY) ?: DEFAULT_REPOSITORY
    }

    fun setRepository(repositorySlug: String): Boolean {
        val cleaned = repositorySlug.trim()
        if (!GitHubReleaseParser.isValidRepositorySlug(cleaned)) return false
        prefs.edit().putString(KEY_REPOSITORY, cleaned).apply()
        return true
    }

    fun getInstalledVersionName(): String {
        return runCatching {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            info.versionName ?: "0.1.0"
        }.getOrDefault("0.1.0")
    }

    fun checkForUpdate(): UpdateCheckResult {
        val repo = getRepository()
        val currentVersion = getInstalledVersionName()
        val endpoint = "https://api.github.com/repos/$repo/releases/latest"

        return try {
            val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Atlas-Android/$currentVersion")
            }

            try {
                val code = connection.responseCode
                when (code) {
                    HttpURLConnection.HTTP_OK -> {
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        val release = GitHubReleaseParser.parseLatestRelease(body)
                            ?: return UpdateCheckResult.Error("Nenhum arquivo .apk encontrado na última release de $repo.")

                        if (GitHubReleaseParser.isRemoteVersionNewer(currentVersion, release.versionName)) {
                            UpdateCheckResult.UpdateAvailable(release)
                        } else {
                            UpdateCheckResult.UpToDate(currentVersion)
                        }
                    }

                    HttpURLConnection.HTTP_NOT_FOUND ->
                        UpdateCheckResult.Error("Nenhuma release publicada em $repo.")

                    HttpURLConnection.HTTP_FORBIDDEN ->
                        UpdateCheckResult.Error("Limite da API do GitHub atingido. Tente mais tarde.")

                    else ->
                        UpdateCheckResult.Error("Falha ao consultar GitHub (HTTP $code).")
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            UpdateCheckResult.Error("Sem conexão com o GitHub para verificar atualização.")
        } catch (e: Exception) {
            UpdateCheckResult.Error("Erro ao verificar atualização: ${e.message ?: "desconhecido"}")
        }
    }

    @Throws(IOException::class)
    fun downloadApk(
        release: GitHubReleaseInfo,
        onProgress: ((Int) -> Unit)? = null
    ): File {
        if (!GitHubReleaseParser.isTrustedDownloadUrl(release.apkDownloadUrl)) {
            throw IOException("URL de download não confiável.")
        }

        val updatesDir = File(appContext.filesDir, UPDATES_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

        // Remove APKs antigos antes de baixar o novo.
        updatesDir.listFiles()?.forEach { old ->
            if (old.isFile) old.delete()
        }

        val safeFileName = release.apkAssetName
            .substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifEmpty { "atlas-update.apk" }

        val tempFile = File(updatesDir, "$safeFileName.part")
        val finalFile = File(updatesDir, safeFileName)

        val connection = (URL(release.apkDownloadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = TIMEOUT_MS
            readTimeout = DOWNLOAD_READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Atlas-Android/${getInstalledVersionName()}")
        }

        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("Falha ao baixar APK (HTTP $code).")
            }

            val totalBytes = connection.contentLengthLong
            var downloaded = 0L
            var lastReportedPct = -1

            connection.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0L && onProgress != null) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (tempFile.length() == 0L) {
                tempFile.delete()
                throw IOException("O APK baixado está vazio.")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.delete()
                throw IOException("Não foi possível salvar o APK em filesDir/updates/.")
            }

            return finalFile
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownSourcesSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun createInstallIntent(apkFile: File): Intent {
        val apkUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    companion object {
        const val DEFAULT_REPOSITORY = "Fred-22-glitch/atlas"
        const val UPDATES_DIR_NAME = "updates"
        private const val PREFS_NAME = "atlas_updater_prefs"
        private const val KEY_REPOSITORY = "github_repository"
        private const val TIMEOUT_MS = 10_000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
    }
}
