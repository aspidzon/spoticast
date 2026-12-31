package dev.spoticast.app.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogStore {
    private const val MAX_LINES = 400
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val reusableDate = Date()
    private val apiKeyRegex = Regex("spak_[A-Za-z0-9_\\-\\.]+")
    private val ansiRegex = Regex("\\u001B\\[[0-9;]*[A-Za-z]")

    private val buffer = ArrayDeque<String>(MAX_LINES)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun info(tag: String, message: String) = append("I", tag, message)
    fun warn(tag: String, message: String) = append("W", tag, message)
    fun error(tag: String, message: String) = append("E", tag, message)
    fun process(stream: String, line: String) = append(stream, "soloist", line)

    fun redactSecrets(text: String): String {
        var out = text
        if (out.contains("spak_")) {
            out = apiKeyRegex.replace(out, "spak_***REDACTED***")
        }
        if (out.indexOf('\u001B') >= 0) {
            out = ansiRegex.replace(out, "")
        }
        return out
    }

    private fun append(level: String, tag: String, message: String) {
        val safeMsg = redactSecrets(message).trimEnd()
        if (safeMsg.isEmpty()) return

        val snapshot: List<String>? = synchronized(lock) {
            reusableDate.time = System.currentTimeMillis()
            val ts = timeFormat.format(reusableDate)
            if (buffer.size >= MAX_LINES) {
                buffer.removeFirst()
            }
            buffer.addLast("$ts [$level/$tag] $safeMsg")
            // Avoid copying the entire ring buffer on every line when Logs UI is closed.
            if (_lines.subscriptionCount.value > 0) buffer.toList() else null
        }
        if (snapshot != null) {
            _lines.value = snapshot
        }
    }

    fun syncSnapshot() {
        _lines.value = synchronized(lock) { buffer.toList() }
    }

    fun clear() {
        synchronized(lock) { buffer.clear() }
        _lines.value = emptyList()
    }

    fun exportAsText(): String = synchronized(lock) { buffer.joinToString("\n") }

    fun exportLastAsText(maxLines: Int = 200): String = synchronized(lock) {
        if (buffer.size <= maxLines) {
            buffer.joinToString("\n")
        } else {
            buffer.subList(buffer.size - maxLines, buffer.size).joinToString("\n")
        }
    }
}
