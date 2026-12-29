package dev.spoticast.app.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

object LogStore {
    private const val MAX_LINES = 1000
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.US)
    }
    private val apiKeyRegex = Regex("spak_[A-Za-z0-9_\\-\\.]+")
    private val ansiRegex = Regex("\\u001B\\[[0-9;]*[A-Za-z]")

    private val buffer = ConcurrentLinkedDeque<String>()
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun info(tag: String, message: String) = append("I", tag, message)
    fun warn(tag: String, message: String) = append("W", tag, message)
    fun error(tag: String, message: String) = append("E", tag, message)
    fun process(stream: String, line: String) = append(stream, "soloist", line)

    fun redactSecrets(text: String): String =
        ansiRegex.replace(apiKeyRegex.replace(text, "spak_***REDACTED***"), "")

    private fun append(level: String, tag: String, message: String) {
        val ts = timeFormat.get()!!.format(Date())
        val safeMsg = redactSecrets(message).trimEnd()
        if (safeMsg.isEmpty()) return
        val entry = "$ts [$level/$tag] $safeMsg"
        buffer.addLast(entry)
        while (buffer.size > MAX_LINES) {
            buffer.pollFirst()
        }
        _lines.value = buffer.toList()
    }

    fun clear() {
        buffer.clear()
        _lines.value = emptyList()
    }

    fun exportAsText(): String = _lines.value.joinToString("\n")

    fun exportLastAsText(maxLines: Int = 200): String {
        val current = _lines.value
        return if (current.size <= maxLines) {
            current.joinToString("\n")
        } else {
            current.takeLast(maxLines).joinToString("\n")
        }
    }
}
