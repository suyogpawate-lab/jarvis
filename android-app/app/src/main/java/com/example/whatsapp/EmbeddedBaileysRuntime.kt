package com.example.whatsapp

import android.content.Context
import android.util.Base64
import android.util.Log
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import com.example.data.ProviderSecretStore
import java.util.zip.ZipInputStream

/**
 * Starts the private Baileys runtime inside this app process.
 *
 * Node Mobile supports one Node instance per application process; it is deliberately
 * started once and kept alive while JarvisWhatsAppBridgeService is active.
 */
internal object EmbeddedBaileysRuntime {
    private const val TAG = "JARVIS-BAILEYS-NODE"
    private const val BUNDLE_ASSET = "whatsapp-runtime.zip"
    private const val MAX_UNPACKED_BYTES = 512L * 1024L * 1024L

    private val lock = Any()
    private val runner = Executors.newSingleThreadExecutor { task ->
        Thread(task, "jarvis-embedded-node").apply { isDaemon = false }
    }

    @Volatile private var startRequested = false
    @Volatile private var runtimeFailure: String? = null

    private external fun startNodeNative(
        arguments: Array<String>,
        workingDirectory: String,
        logPath: String,
        bridgeToken: String
    ): Int

    fun start(context: Context): Result<Unit> = synchronized(lock) {
        runtimeFailure?.let { return Result.failure(IllegalStateException(it)) }
        if (startRequested) return Result.success(Unit)

        runCatching {
            val app = context.applicationContext
            val root = File(app.filesDir, "whatsapp-runtime")
            installBundle(app, root)

            val secrets = ProviderSecretStore(app)
            val bridgeToken = secrets.getBaileysBridgeToken().ifBlank {
                val bytes = ByteArray(32)
                SecureRandom().nextBytes(bytes)
                Base64.encodeToString(
                    bytes,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                ).also(secrets::saveBaileysBridgeToken)
            }

            // Load libnode before the JNI shim which links against it.
            System.loadLibrary("node")
            System.loadLibrary("jarvis_node")

            val bridge = File(root, "bridge.js")
            check(bridge.isFile) { "Embedded WhatsApp bridge script is missing." }
            check(File(root, "node_modules/@whiskeysockets/baileys/package.json").isFile) {
                "Baileys package is missing from the embedded runtime bundle."
            }

            File(root, "auth").mkdirs()
            File(root, "data").mkdirs()
            startRequested = true

            runner.execute {
                try {
                    val rc = startNodeNative(
                        arrayOf("node", bridge.absolutePath),
                        root.absolutePath,
                        File(root, "node-runtime.log").absolutePath,
                        bridgeToken
                    )
                    if (rc != 0) {
                        runtimeFailure = "Embedded Node runtime exited with code $rc. Restart JARVIS to retry."
                        Log.e(TAG, runtimeFailure!!)
                    } else {
                        runtimeFailure = "Embedded Node runtime stopped. Restart JARVIS to retry."
                        Log.w(TAG, runtimeFailure!!)
                    }
                } catch (error: Throwable) {
                    runtimeFailure = "Embedded Node runtime failed: ${error.message ?: error.javaClass.simpleName}"
                    Log.e(TAG, runtimeFailure!!, error)
                }
            }
            Log.i(TAG, "Embedded Node runtime requested for private Baileys bridge.")
        }.onFailure { error ->
            runtimeFailure = error.message ?: "Could not install the embedded Baileys runtime."
            Log.e(TAG, "Unable to start embedded Baileys runtime", error)
        }.map { Unit }
    }

    private fun installBundle(context: Context, destination: File) {
        val marker = File(destination, ".runtime-installed")
        if (marker.isFile &&
            File(destination, "bridge.js").isFile &&
            File(destination, "node_modules/@whiskeysockets/baileys/package.json").isFile
        ) return

        destination.deleteRecursively()
        check(destination.mkdirs() || destination.isDirectory) {
            "Could not create the private WhatsApp runtime directory."
        }

        var totalBytes = 0L
        context.assets.open(BUNDLE_ASSET).use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val output = File(destination, entry.name)
                    val rootPath = destination.canonicalPath + File.separator
                    check(output.canonicalPath.startsWith(rootPath)) {
                        "Invalid path in embedded WhatsApp runtime bundle."
                    }

                    if (entry.isDirectory) {
                        output.mkdirs()
                    } else {
                        output.parentFile?.mkdirs()
                        output.outputStream().buffered().use { sink ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                totalBytes += count
                                check(totalBytes <= MAX_UNPACKED_BYTES) {
                                    "Embedded WhatsApp runtime bundle exceeds the 512 MiB safety limit."
                                }
                                sink.write(buffer, 0, count)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
        }

        check(File(destination, "bridge.js").isFile) {
            "Embedded WhatsApp runtime bundle does not contain bridge.js."
        }
        check(File(destination, "node_modules/@whiskeysockets/baileys/package.json").isFile) {
            "Embedded WhatsApp runtime bundle does not contain Baileys dependencies."
        }
        marker.writeText("installed")
    }
}
