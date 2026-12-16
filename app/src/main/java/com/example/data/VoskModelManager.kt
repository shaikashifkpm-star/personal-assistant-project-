package com.example.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class VoskModelState(
    val isReady: Boolean = false,
    val isDownloading: Boolean = false,
    val progress: Float = 0f,
    val statusMessage: String? = null,
    val error: String? = null
)

class VoskModelManager(private val context: Context) {

    companion object {
        private const val TAG = "VoskModelManager"
        private const val MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private const val MODEL_FOLDER_NAME = "en-us"
    }

    private val rootDir: File
        get() = File(context.filesDir, "vosk_models")

    val modelDirectory: File
        get() = File(rootDir, MODEL_FOLDER_NAME)

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val _state = MutableStateFlow(VoskModelState(isReady = checkModelExists()))
    val state: StateFlow<VoskModelState> = _state.asStateFlow()

    fun checkModelExists(): Boolean {
        val dir = modelDirectory
        if (!dir.exists() || !dir.isDirectory) return false
        val amFile = File(dir, "am/final.mdl")
        val confFile = File(dir, "conf/mfcc.conf")
        return amFile.exists() && confFile.exists()
    }

    fun refreshState() {
        val ready = checkModelExists()
        _state.value = _state.value.copy(isReady = ready)
    }

    suspend fun downloadAndInstallModel(): Result<File> = withContext(Dispatchers.IO) {
        if (checkModelExists()) {
            _state.value = VoskModelState(isReady = true)
            return@withContext Result.success(modelDirectory)
        }

        _state.value = VoskModelState(
            isReady = false,
            isDownloading = true,
            progress = 0f,
            statusMessage = "Connecting to model host…",
            error = null
        )

        val tempZip = File(context.cacheDir, "vosk-en-us.zip")
        val tempExtractDir = File(context.cacheDir, "vosk-extract-tmp")

        try {
            if (tempZip.exists()) tempZip.delete()
            if (tempExtractDir.exists()) tempExtractDir.deleteRecursively()
            tempExtractDir.mkdirs()

            val request = Request.Builder().url(MODEL_URL).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Download failed with HTTP ${response.code}")
                }
                val body = response.body ?: throw IllegalStateException("Empty response body")
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempZip).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0) {
                                val fraction = (downloadedBytes.toFloat() / totalBytes.toFloat())
                                    .coerceIn(0f, 0.85f)
                                _state.value = _state.value.copy(
                                    progress = fraction,
                                    statusMessage = "Downloading offline pack (${downloadedBytes / (1024 * 1024)} MB)…"
                                )
                            }
                        }
                    }
                }
            }

            _state.value = _state.value.copy(
                progress = 0.9f,
                statusMessage = "Extracting acoustic model…"
            )

            val canonicalExtractRoot = tempExtractDir.canonicalPath
            ZipInputStream(BufferedInputStream(tempZip.inputStream())).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(tempExtractDir, entry.name)
                    val canonicalDest = outFile.canonicalPath
                    if (!canonicalDest.startsWith(canonicalExtractRoot + File.separator)) {
                        throw SecurityException("Invalid zip entry path: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val extractedModelRoot = tempExtractDir.listFiles()?.firstOrNull {
                it.isDirectory && File(it, "am/final.mdl").exists()
            } ?: if (File(tempExtractDir, "am/final.mdl").exists()) {
                tempExtractDir
            } else {
                throw IllegalStateException("Extracted archive missing acoustic model files")
            }

            rootDir.mkdirs()
            if (modelDirectory.exists()) {
                modelDirectory.deleteRecursively()
            }
            if (!extractedModelRoot.renameTo(modelDirectory)) {
                extractedModelRoot.copyRecursively(modelDirectory, overwrite = true)
            }

            if (!checkModelExists()) {
                throw IllegalStateException("Installed model verification failed")
            }

            _state.value = VoskModelState(
                isReady = true,
                isDownloading = false,
                progress = 1f,
                statusMessage = "Universal offline pack ready",
                error = null
            )
            Result.success(modelDirectory)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to install Vosk offline model", e)
            _state.value = VoskModelState(
                isReady = checkModelExists(),
                isDownloading = false,
                progress = 0f,
                statusMessage = null,
                error = e.localizedMessage ?: "Failed to download offline speech model"
            )
            Result.failure(e)
        } finally {
            runCatching { tempZip.delete() }
            runCatching { tempExtractDir.deleteRecursively() }
        }
    }

    suspend fun deleteModel() = withContext(Dispatchers.IO) {
        runCatching {
            if (modelDirectory.exists()) {
                modelDirectory.deleteRecursively()
            }
        }
        _state.value = VoskModelState(isReady = false)
    }
}
