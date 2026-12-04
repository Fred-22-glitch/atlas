package com.alfredo.atlas.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

enum class QwenModelPreset(
    val id: String,
    val displayName: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedBytes: Long,
    val minFreeSpaceBytes: Long
) {
    QWEN3_4B(
        id = "qwen3_4b",
        displayName = "Qwen 3 4B (Mais inteligente • ~2,33 GB)",
        fileName = "Qwen3-4B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
        expectedBytes = 2_497_280_256L,
        minFreeSpaceBytes = 2_750_000_000L
    ),
    QWEN_3B(
        id = "qwen_3b",
        displayName = "Qwen 2.5 3B (Equilibrado • ~1,96 GB)",
        fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
        expectedBytes = 2_104_932_768L,
        minFreeSpaceBytes = 2_350_000_000L
    ),
    QWEN_1_5B(
        id = "qwen_1_5b",
        displayName = "Qwen 2.5 1.5B (Mais rápido • ~1,04 GB)",
        fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        expectedBytes = 1_117_320_736L,
        minFreeSpaceBytes = 1_350_000_000L
    );

    companion object {
        fun fromId(id: String?): QwenModelPreset =
            entries.firstOrNull { it.id == id } ?: QWEN3_4B
    }
}

class ModelStorageManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getModelsDir(): File {
        val dir = File(appContext.filesDir, MODELS_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun listInstalledModels(): List<File> {
        val dir = getModelsDir()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    fun getActiveModelFile(): File? {
        val installed = listInstalledModels()
        if (installed.isEmpty()) return null
        val selectedName = prefs.getString(KEY_ACTIVE_MODEL, null)
        return installed.firstOrNull { it.name == selectedName } ?: installed.first()
    }

    fun setActiveModel(fileName: String) {
        prefs.edit().putString(KEY_ACTIVE_MODEL, fileName).apply()
    }

    @Throws(IOException::class)
    suspend fun downloadPreset(
        preset: QwenModelPreset,
        onProgress: ((downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit)? = null
    ): File {
        val modelsDir = getModelsDir()
        if (modelsDir.usableSpace < preset.minFreeSpaceBytes) {
            throw IOException(
                "Espaço livre insuficiente no aparelho (necessário ao menos ${formatBytes(preset.minFreeSpaceBytes)})."
            )
        }

        val tempFile = File(modelsDir, "${preset.fileName}.part")
        val finalFile = File(modelsDir, preset.fileName)
        if (tempFile.exists()) tempFile.delete()

        val connection = openConnectionFollowingRedirects(preset.downloadUrl)
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("Falha ao baixar ${preset.displayName} (HTTP $code).")
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0L } ?: preset.expectedBytes
            var downloaded = 0L
            var lastReportedPct = -1

            connection.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        currentCoroutineContext().ensureActive()
                        output.write(buffer, 0, read)
                        downloaded += read
                        val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        if (pct != lastReportedPct) {
                            lastReportedPct = pct
                            onProgress?.invoke(downloaded, totalBytes, pct)
                        }
                    }
                    output.flush()
                }
            }

            if (tempFile.length() < 100L * 1024L * 1024L) {
                tempFile.delete()
                throw IOException("Download incompleto do modelo.")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.delete()
                throw IOException("Falha ao salvar modelo em filesDir/models/.")
            }

            setActiveModel(finalFile.name)
            return finalFile
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    @Throws(IOException::class)
    fun importModelFromUri(uri: Uri): File {
        val rawName = resolveDisplayName(uri) ?: "qwen-local.gguf"
        val safeName = sanitizeModelFileName(rawName)
        val modelsDir = getModelsDir()
        val tempFile = File(modelsDir, "$safeName.part")
        val finalFile = File(modelsDir, safeName)

        if (tempFile.exists()) tempFile.delete()

        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IOException("Não foi possível abrir o arquivo selecionado.")

        try {
            input.use { source ->
                tempFile.outputStream().use { target ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    var read: Int
                    while (source.read(buffer).also { read = it } != -1) {
                        target.write(buffer, 0, read)
                    }
                    target.flush()
                }
            }
            if (tempFile.length() == 0L) {
                tempFile.delete()
                throw IOException("O arquivo GGUF selecionado está vazio.")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.delete()
                throw IOException("Falha ao finalizar cópia do modelo para filesDir/models/.")
            }
            setActiveModel(finalFile.name)
            return finalFile
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        }
    }

    fun deleteModel(fileName: String): Boolean {
        val file = File(getModelsDir(), fileName)
        val deleted = file.exists() && file.delete()
        if (deleted && prefs.getString(KEY_ACTIVE_MODEL, null) == fileName) {
            prefs.edit().remove(KEY_ACTIVE_MODEL).apply()
        }
        return deleted
    }

    fun formatSize(file: File): String = formatBytes(file.length())

    fun formatBytes(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) {
            String.format(Locale.US, "%.2f GB", gb)
        } else {
            val mb = bytes / (1024.0 * 1024.0)
            String.format(Locale.US, "%.0f MB", mb)
        }
    }

    private fun openConnectionFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Atlas-Android/1.0.0")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirecionamento inválido ao baixar o modelo.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("Excesso de redirecionamentos ao baixar o modelo.")
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    companion object {
        const val MODELS_DIR_NAME = "models"
        private const val MAX_REDIRECTS = 6
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val PREFS_NAME = "atlas_model_prefs"
        private const val KEY_ACTIVE_MODEL = "active_model_file"
        private const val COPY_BUFFER_SIZE = 256 * 1024

        fun sanitizeModelFileName(rawName: String): String {
            val base = rawName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
                .ifEmpty { "qwen-local.gguf" }
            return if (base.endsWith(".gguf", ignoreCase = true)) base else "$base.gguf"
        }
    }
}
