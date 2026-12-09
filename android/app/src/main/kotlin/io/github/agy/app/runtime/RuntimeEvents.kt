package io.github.agy.app.runtime

import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.EventChannel

/**
 * Single sink for the `io.github.agy.app/runtime/events` EventChannel.
 * All emissions are marshalled onto the main thread.
 */
class RuntimeEvents {
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var sink: EventChannel.EventSink? = null

    fun attach(s: EventChannel.EventSink?) {
        sink = s
    }

    fun detach() {
        sink = null
    }

    private fun emit(payload: Map<String, Any?>) {
        main.post { sink?.success(payload) }
    }

    fun install(phase: String, progress: Double, detail: String?) = emit(
        mapOf("type" to "install", "phase" to phase, "progress" to progress, "detail" to detail)
    )

    fun runtime(phase: String, detail: String? = null, code: Int = 0) = emit(
        mapOf("type" to "runtime", "phase" to phase, "detail" to detail, "code" to code)
    )

    fun agent(phase: String, code: Int = 0) = emit(
        mapOf("type" to "agent", "phase" to phase, "code" to code)
    )

    fun stdout(line: String) = emit(mapOf("type" to "stdout", "line" to line))
    fun stderr(line: String) = emit(mapOf("type" to "stderr", "line" to line))
    fun log(stream: String, text: String) = emit(
        mapOf("type" to "log", "stream" to stream, "text" to text)
    )
}
