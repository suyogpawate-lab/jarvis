package com.example.voice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * In-process controller for the bundled JARVIS Mirage ARM64 worker.
 *
 * The worker protocol is 3 big-endian uint32 values (width, height, RGB byte
 * count), followed by one RGB24 frame; each response is a JSON line. The model
 * runs locally and never sends captured pixels over the network.
 */
class MirageVisionEngine(context: Context) {
    companion object {
        @Volatile private var sharedInstance: MirageVisionEngine? = null

        fun getInstance(context: Context): MirageVisionEngine =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: MirageVisionEngine(context.applicationContext).also { sharedInstance = it }
            }

        private const val TAG = "JARVIS-MIRAGE"
        private const val MAX_SIDE = 1024
        private const val MAX_FRAME_BYTES = 4 * 1024 * 1024
        private const val READY_TIMEOUT_SECONDS = 45L
        private const val INFERENCE_TIMEOUT_SECONDS = 40L
    }

    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "mirage-engine")
    private val analysisMutex = Mutex()
    private val idleCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var idleCleanupJob: Job? = null
    private val stdoutExecutor = Executors.newSingleThreadExecutor()
    private val stderrExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var process: Process? = null
    @Volatile private var input: DataOutputStream? = null
    @Volatile private var output: BufferedReader? = null

    suspend fun analyze(jpeg: ByteArray): Result<JSONObject> {
        return try {
            analysisMutex.withLock {
                withContext(Dispatchers.IO) {
            runCatching {
            require(jpeg.isNotEmpty()) { "No screen frame is available." }
            ensureStarted()
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                ?: error("Mirage could not decode the captured screen frame.")
            val scaled = scaleForWorker(bitmap)
            try {
                val width = scaled.width
                val height = scaled.height
                val rgb = toRgb24(scaled)
                require(rgb.size <= MAX_FRAME_BYTES) { "Screen frame exceeds Mirage's 4 MiB RGB limit." }

                val writer = input ?: error("Mirage worker input is not ready.")
                writer.writeInt(width)
                writer.writeInt(height)
                writer.writeInt(rgb.size)
                writer.write(rgb)
                writer.flush()

                val reader = output ?: error("Mirage worker output is not ready.")
                val future = stdoutExecutor.submit<String?> { reader.readLine() }
                val line = try {
                    future.get(INFERENCE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                } catch (error: Exception) {
                    future.cancel(true)
                    stopWorker()
                    throw IllegalStateException("Mirage inference timed out or the worker stopped.", error)
                } ?: run {
                    stopWorker()
                    error("Mirage worker exited without returning a result.")
                }

                val json = JSONObject(line)
                if (!json.optBoolean("ok", true)) {
                    error(json.optString("error").ifBlank { "Mirage could not analyze this frame." })
                }
                json
            } finally {
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
            }
                }
            }
                }
        } finally {
            scheduleIdleShutdown()
        }
    }

    private fun scheduleIdleShutdown() {
        idleCleanupJob?.cancel()
        idleCleanupJob = idleCleanupScope.launch {
            delay(120_000L)
            analysisMutex.withLock {
                stopWorker()
                Log.i(TAG, "Mirage worker stopped after 2 minutes idle to release model RAM.")
            }
        }
    }

    @Synchronized
    private fun ensureStarted() {
        if (process?.isAlive == true && input != null && output != null) return

        stopWorker()
        val worker = copyAsset("mirage/mirage_worker", File(root, "mirage_worker"))
        val model = copyAsset("mirage/mirage.cact", File(root, "mirage.cact"))
        worker.setExecutable(true, true)

        val nativeDir = appContext.applicationInfo.nativeLibraryDir
        val builder = ProcessBuilder(worker.absolutePath, model.absolutePath)
            .directory(root)
            .redirectErrorStream(false)
        val oldPath = builder.environment()["LD_LIBRARY_PATH"].orEmpty()
        builder.environment()["LD_LIBRARY_PATH"] =
            listOf(root.absolutePath, nativeDir, oldPath).filter { it.isNotBlank() }.joinToString(File.pathSeparator)

        val child = builder.start()
        process = child
        input = DataOutputStream(child.outputStream)
        output = BufferedReader(InputStreamReader(child.inputStream, Charsets.UTF_8))

        stderrExecutor.execute {
            runCatching {
                child.errorStream.bufferedReader().useLines { lines ->
                    lines.forEach { Log.w(TAG, it.take(1000)) }
                }
            }
        }

        val future = stdoutExecutor.submit<String?> { output?.readLine() }
        val ready = try {
            future.get(READY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (error: Exception) {
            future.cancel(true)
            stopWorker()
            throw IllegalStateException("Mirage worker did not become ready.", error)
        } ?: run {
            stopWorker()
            error("Mirage worker exited before its readiness handshake.")
        }

        val handshake = JSONObject(ready)
        check(handshake.optBoolean("ready", false) && handshake.optString("model") == "mirage") {
            "Unexpected Mirage worker handshake: " + ready.take(500)
        }
        Log.i(TAG, "Mirage ARM64 worker ready.")
    }

    private fun scaleForWorker(source: Bitmap): Bitmap {
        val maxSide = maxOf(source.width, source.height)
        if (maxSide <= MAX_SIDE) return source
        val scale = MAX_SIDE.toFloat() / maxSide
        val width = (source.width * scale).toInt().coerceAtLeast(1)
        val height = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, width, height, true)
    }

    private fun toRgb24(bitmap: Bitmap): ByteArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val rgb = ByteArray(pixels.size * 3)
        var offset = 0
        for (pixel in pixels) {
            rgb[offset++] = ((pixel shr 16) and 0xff).toByte()
            rgb[offset++] = ((pixel shr 8) and 0xff).toByte()
            rgb[offset++] = (pixel and 0xff).toByte()
        }
        return rgb
    }

    private fun copyAsset(assetPath: String, destination: File): File {
        if (destination.isFile && destination.length() > 0L) return destination
        destination.parentFile?.mkdirs()
        appContext.assets.open(assetPath).use { source ->
            destination.outputStream().buffered().use { sink -> source.copyTo(sink) }
        }
        check(destination.isFile && destination.length() > 0L) {
            "Bundled Mirage asset is empty: " + assetPath
        }
        return destination
    }

    @Synchronized
    fun stopWorker() {
        runCatching { input?.close() }
        input = null
        output = null
        process?.destroy()
        runCatching {
            if (process?.waitFor(500, TimeUnit.MILLISECONDS) == false) process?.destroyForcibly()
        }
        process = null
    }
}
