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
            info.versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    fun checkForUpdate(): UpdateCheckResult {
        val repo = getRepository()
        val currentVersion = getInstalledVersionName()

        // 1. Consulta web direta (sem limite de 60 req/h da api.github.com em IPs CGNAT).
        val webResult = checkViaWebRedirect(repo, currentVersion)
        if (webResult !is UpdateCheckResult.Error) {
            return webResult
        }

        // 2. Fallback para API JSON caso o fluxo web falhe.
        val apiResult = checkViaApiJson(repo, currentVersion)
        return if (apiResult !is UpdateCheckResult.Error) apiResult else webResult
    }

    private fun checkViaWebRedirect(repo: String, currentVersion: String): UpdateCheckResult {
        return try {
            val latestUrl = "https://github.com/$repo/releases/latest"
            val redirectConn = (URL(latestUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("User-Agent", "Atlas-Android/$currentVersion")
            }

            val tagName = try {
                val code = redirectConn.responseCode
                when (code) {
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307,
                    308 -> {
                        val location = redirectConn.getHeaderField("Location")
                        GitHubReleaseParser.extractTagFromRedirectUrl(location)
                            ?: return UpdateCheckResult.Error("Nenhuma release encontrada em $repo.")
                    }
                    HttpURLConnection.HTTP_NOT_FOUND ->
                        return UpdateCheckResult.Error("Nenhuma release publicada em $repo.")
                    else ->
                        return UpdateCheckResult.Error("Não foi possível consultar releases em $repo (HTTP $code).")
                }
            } finally {
                redirectConn.disconnect()
            }

            if (!GitHubReleaseParser.isRemoteVersionNewer(currentVersion, tagName)) {
                return UpdateCheckResult.UpToDate(currentVersion)
            }

            val assetsUrl = "https://github.com/$repo/releases/expanded_assets/$tagName"
            val assetsConn = (URL(assetsUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("User-Agent", "Atlas-Android/$currentVersion")
            }

            try {
                if (assetsConn.responseCode != HttpURLConnection.HTTP_OK) {
                    return UpdateCheckResult.Error("Falha ao listar arquivos da release $tagName.")
                }
                val html = assetsConn.inputStream.bufferedReader().use { it.readText() }
                val release = GitHubReleaseParser.parseExpandedAssetsHtml(tagName, html)
                    ?: return UpdateCheckResult.Error("Nenhum arquivo .apk encontrado na release $tagName.")
                UpdateCheckResult.UpdateAvailable(release)
            } finally {
                assetsConn.disconnect()
            }
        } catch (_: IOException) {
            UpdateCheckResult.Error("Sem conexão com o GitHub para verificar atualização.")
        } catch (e: Exception) {
            UpdateCheckResult.Error("Erro ao verificar atualização: ${e.message ?: "desconhecido"}")
        }
    }

    private fun checkViaApiJson(repo: String, currentVersion: String): UpdateCheckResult {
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
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        val release = GitHubReleaseParser.parseLatestRelease(body)
                            ?: return UpdateCheckResult.Error("Nenhum .apk encontrado na última release de $repo.")
                        if (GitHubReleaseParser.isRemoteVersionNewer(currentVersion, release.versionName)) {
                            UpdateCheckResult.UpdateAvailable(release)
                        } else {
                            UpdateCheckResult.UpToDate(currentVersion)
                        }
                    }
                    else -> UpdateCheckResult.Error("Falha na API do GitHub (HTTP $code).")
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            UpdateCheckResult.Error("Sem conexão com a API do GitHub.")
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

        updatesDir.listFiles()?.forEach { old ->
            if (old.isFile) old.delete()
        }

        val safeFileName = release.apkAssetName
            .substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifEmpty { "atlas-update.apk" }

        val tempFile = File(updatesDir, "$safeFileName.part")
        val finalFile = File(updatesDir, safeFileName)

        val connection = openFollowingRedirects(release.apkDownloadUrl)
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

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = TIMEOUT_MS
                readTimeout = DOWNLOAD_READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Atlas-Android/${getInstalledVersionName()}")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Redirecionamento inválido ao baixar APK.")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IOException("Excesso de redirecionamentos ao baixar APK.")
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
