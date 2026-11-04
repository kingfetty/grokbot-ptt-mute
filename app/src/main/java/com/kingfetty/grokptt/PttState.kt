package com.kingfetty.grokptt

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MuteState(val label: String) { MUTED("Muted"), UNMUTED("Unmuted"), UNKNOWN("Unknown") }

data class PttStatus(
    val serviceConnected: Boolean = false,
    val grokForeground: Boolean = false,
    val voiceDetected: Boolean = false,
    val muteState: MuteState = MuteState.UNKNOWN,
    val talking: Boolean = false,
    val lastDumpPath: String? = null,
)

/** Live state published by the accessibility service and observed by the UI and the notification. */
object PttState {
    private val _status = MutableStateFlow(PttStatus())
    val status: StateFlow<PttStatus> = _status.asStateFlow()
    fun update(transform: (PttStatus) -> PttStatus) = _status.update(transform)
}

/** Logcat (tag GrokPTT) + a small in-memory rolling log shown in the app. */
object PttLog {
    const val TAG = "GrokPTT"
    private const val MAX = 200
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun i(msg: String) { Log.i(TAG, msg); add("I", msg) }
    fun w(msg: String) { Log.w(TAG, msg); add("W", msg) }
    fun e(msg: String, t: Throwable? = null) { Log.e(TAG, msg, t); add("E", msg + (t?.let { ": ${it.javaClass.simpleName} ${it.message}" } ?: "")) }
    fun clear() { _lines.value = emptyList() }

    private fun add(level: String, msg: String) {
        val line = "${synchronized(fmt) { fmt.format(Date()) }} $level $msg"
        _lines.update { (it + line).takeLast(MAX) }
    }
}
