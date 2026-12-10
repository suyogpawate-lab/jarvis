package dev.jarvis.screencast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ControlAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "JARVIS-SCREEN-CONTROL"
        private const val PORT = 21341
    }

    @Volatile private var listener: ServerSocket? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "Accessibility control connected; binding loopback port $PORT.")
        worker.execute {
            while (!Thread.currentThread().isInterrupted) {
                try {
                    ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1")).use { server ->
                        listener = server
                        Log.i(TAG, "Control socket listening on 127.0.0.1:$PORT.")
                        while (!server.isClosed && !Thread.currentThread().isInterrupted) {
                            server.accept().use { client ->
                                client.soTimeout = 12_000
                                val line = BufferedReader(
                                    InputStreamReader(client.getInputStream(), Charsets.UTF_8)
                                ).readLine()
                                val result = try {
                                    if (line.isNullOrBlank() || line.length > 32_768) {
                                        JSONObject().put("ok", false).put("error", "invalid request")
                                    } else {
                                        runAction(JSONObject(line))
                                    }
                                } catch (error: Exception) {
                                    Log.w(TAG, "Control request failed: ${error.message}", error)
                                    JSONObject().put("ok", false).put("error", error.message ?: "action failed")
                                }
                                client.getOutputStream().write((result.toString() + "\n").toByteArray(Charsets.UTF_8))
                                client.getOutputStream().flush()
                            }
                        }
                    }
                } catch (error: Exception) {
                    if (!Thread.currentThread().isInterrupted) {
                        Log.w(TAG, "Control socket stopped; retrying.", error)
                        try { Thread.sleep(500) } catch (_: InterruptedException) { return@execute }
                    }
                } finally {
                    listener = null
                }
            }
        }
    }

    private fun runAction(req: JSONObject): JSONObject {
        val action = req.optString("action", "").lowercase()
        if (action == "snapshot") return buildSnapshot()
        if (action == "click_element") {
            val index = req.optInt("element_index", -1)
            if (index !in 0..249) return JSONObject().put("ok", false).put("error", "invalid element_index")
            val root = rootInActiveWindow
                ?: return JSONObject().put("ok", false).put("error", "no active accessibility window")
            return try {
                val target = findNodeByIndex(root, index)
                val clicked = try {
                    target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
                } finally {
                    target?.recycle()
                }
                JSONObject().put("ok", clicked).put("action", action).put("element_index", index)
            } finally {
                root.recycle()
            }
        }

        val ok = when (action) {
            "tap" -> {
                val x = req.getInt("x").toFloat()
                val y = req.getInt("y").toFloat()
                performSwipe(x, y, x + 0.5f, y + 0.5f, 90)
            }
            "swipe" -> performSwipe(
                req.getInt("x1").toFloat(), req.getInt("y1").toFloat(),
                req.getInt("x2").toFloat(), req.getInt("y2").toFloat(),
                req.optLong("duration_ms", 350).coerceIn(80, 1500)
            )
            "type" -> setFocusedText(req.getString("text"))
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            else -> return JSONObject().put("ok", false).put("error", "unsupported action")
        }
        return JSONObject().put("ok", ok).put("action", action)
    }

    private fun buildSnapshot(): JSONObject {
        val root = rootInActiveWindow
            ?: return JSONObject().put("ok", false).put("error", "no active accessibility window")
        val elements = org.json.JSONArray()
        val counter = intArrayOf(0)
        try {
            collectNodes(root, elements, 0, counter)
            val dm = resources.displayMetrics
            return JSONObject()
                .put("ok", true)
                .put("type", "screen_accessibility")
                .put("package", root.packageName?.toString() ?: "")
                .put("screen", JSONObject().put("width", dm.widthPixels).put("height", dm.heightPixels))
                .put("element_count", elements.length())
                .put("truncated", elements.length() >= 250)
                .put("elements", elements)
        } finally {
            root.recycle()
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        output: org.json.JSONArray,
        depth: Int,
        counter: IntArray
    ) {
        if (depth > 18 || counter[0] >= 250) return
        val index = counter[0]++
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        output.put(
            JSONObject()
                .put("element_index", index)
                .put("parent_depth", depth)
                .put("class", node.className?.toString()?.substringAfterLast('.')?.take(80) ?: "")
                .put("text", node.text?.toString()?.take(300) ?: "")
                .put("description", node.contentDescription?.toString()?.take(300) ?: "")
                .put("bounds", org.json.JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom))
                .put("clickable", node.isClickable)
                .put("long_clickable", node.isLongClickable)
                .put("enabled", node.isEnabled)
                .put("focusable", node.isFocusable)
                .put("focused", node.isFocused)
                .put("editable", node.isEditable)
                .put("scrollable", node.isScrollable)
                .put("selected", node.isSelected)
                .put("checked", node.isChecked)
                .put("password", node.isPassword)
                .put("child_count", node.childCount)
        )
        for (i in 0 until node.childCount) {
            if (counter[0] >= 250) break
            val child = node.getChild(i) ?: continue
            try {
                collectNodes(child, output, depth + 1, counter)
            } finally {
                child.recycle()
            }
        }
    }

    private fun findNodeByIndex(root: AccessibilityNodeInfo, wanted: Int): AccessibilityNodeInfo? =
        findNodeRecursive(root, wanted, 0, intArrayOf(0))

    private fun findNodeRecursive(
        node: AccessibilityNodeInfo,
        wanted: Int,
        depth: Int,
        counter: IntArray
    ): AccessibilityNodeInfo? {
        if (depth > 18 || counter[0] >= 250) return null
        val current = counter[0]++
        if (current == wanted) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            if (counter[0] >= 250) break
            val child = node.getChild(i) ?: continue
            val found = try {
                findNodeRecursive(child, wanted, depth + 1, counter)
            } finally {
                child.recycle()
            }
            if (found != null) return found
        }
        return null
    }

    /**
     * dispatchGesture reports queue acceptance separately from gesture completion.
     * Wait for the callback so the loopback client receives a truthful result.
     */
    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long): Boolean {
        val finished = CountDownLatch(1)
        val accepted = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        mainHandler.post {
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
            accepted.set(
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            completed.set(true)
                            finished.countDown()
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            completed.set(false)
                            finished.countDown()
                        }
                    },
                    mainHandler
                )
            )
            if (!accepted.get()) finished.countDown()
        }
        if (!finished.await(3, TimeUnit.SECONDS)) return false
        return accepted.get() && completed.get()
    }

    private fun setFocusedText(text: String): Boolean {
        if (text.isEmpty() || text.length > 2000) return false
        val root = rootInActiveWindow ?: return false
        return try {
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            try {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                node?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) ?: false
            } finally {
                node?.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    override fun onDestroy() {
        try { listener?.close() } catch (_: Exception) {}
        worker.shutdownNow()
        Log.i(TAG, "Accessibility control disconnected.")
        super.onDestroy()
    }
}
