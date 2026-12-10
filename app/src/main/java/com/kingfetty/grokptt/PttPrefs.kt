package com.kingfetty.grokptt

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TriggerMode(val label: String) {
    POWER_SHIZUKU("Power button (Shizuku)"),
    VOLUME("Volume key"),
    OVERLAY_ONLY("Overlay button only"),
}

enum class KeyChoice(val label: String) {
    VOLUME_UP("Volume Up"),
    VOLUME_DOWN("Volume Down"),
    EITHER("Either volume key");

    fun matches(keyCode: Int): Boolean = when (this) {
        VOLUME_UP -> keyCode == KeyEvent.KEYCODE_VOLUME_UP
        VOLUME_DOWN -> keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        EITHER -> keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
    }
}

data class PttSettings(
    val enabled: Boolean = true,
    val trigger: TriggerMode = TriggerMode.VOLUME,
    val volumeFallback: Boolean = true,
    val keyChoice: KeyChoice = KeyChoice.VOLUME_DOWN,
    val muteLabel: String = "Mute",
    val unmuteLabel: String = "Unmute",
    val muteViewId: String = "",
    val unmuteViewId: String = "",
    val voiceMarkers: String = "Hang up, Voice chat",
    val islandIds: String = "voice-call-island-tap, voice-call-island-grabber",
    val islandFallback: Boolean = false,
    val releaseDelayMs: Long = 150,
    val debounceMs: Long = 150,
    val powerPressDelayMs: Long = 0,
    val powerIgnoreWhenScreenOff: Boolean = true,
    val powerMaxHoldMs: Long = 60_000,
    val overlayEnabled: Boolean = false,
    val overlayOnlyInGrok: Boolean = true,
    val haptics: Boolean = true,
    val lockVolume: Boolean = true,
    val overlayX: Int = 40,
    val overlayY: Int = 600,
) {
    fun markerList(): List<String> = splitList(voiceMarkers)
    fun islandIdList(): List<String> = splitList(islandIds)

    /** Volume keys are handled when they are the trigger, or as a fallback in power mode. */
    fun volumeActive(): Boolean =
        trigger == TriggerMode.VOLUME || (trigger == TriggerMode.POWER_SHIZUKU && volumeFallback)

    private fun splitList(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

/** SharedPreferences-backed settings, exposed as a process-wide StateFlow (service + UI share a process). */
object PttPrefs {
    private const val FILE = "ptt_settings"
    private lateinit var prefs: SharedPreferences
    private val _flow = MutableStateFlow(PttSettings())
    val flow: StateFlow<PttSettings> = _flow.asStateFlow()
    val current: PttSettings get() = _flow.value

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _flow.value = read()
    }

    @Synchronized
    fun update(transform: (PttSettings) -> PttSettings) {
        val next = transform(_flow.value)
        if (next == _flow.value) return
        write(next)
        _flow.value = next
    }

    private fun read(): PttSettings {
        val d = PttSettings()
        return PttSettings(
            enabled = prefs.getBoolean("enabled", d.enabled),
            trigger = enumOr(prefs.getString("trigger", null), d.trigger),
            volumeFallback = prefs.getBoolean("volumeFallback", d.volumeFallback),
            keyChoice = enumOr(prefs.getString("keyChoice", null), d.keyChoice),
            muteLabel = prefs.getString("muteLabel", d.muteLabel) ?: d.muteLabel,
            unmuteLabel = prefs.getString("unmuteLabel", d.unmuteLabel) ?: d.unmuteLabel,
            muteViewId = prefs.getString("muteViewId", d.muteViewId) ?: d.muteViewId,
            unmuteViewId = prefs.getString("unmuteViewId", d.unmuteViewId) ?: d.unmuteViewId,
            voiceMarkers = prefs.getString("voiceMarkers", d.voiceMarkers) ?: d.voiceMarkers,
            islandIds = prefs.getString("islandIds", d.islandIds) ?: d.islandIds,
            islandFallback = prefs.getBoolean("islandFallback", d.islandFallback),
            releaseDelayMs = prefs.getLong("releaseDelayMs", d.releaseDelayMs),
            debounceMs = prefs.getLong("debounceMs", d.debounceMs),
            powerPressDelayMs = prefs.getLong("powerPressDelayMs", d.powerPressDelayMs),
            powerIgnoreWhenScreenOff = prefs.getBoolean("powerIgnoreWhenScreenOff", d.powerIgnoreWhenScreenOff),
            powerMaxHoldMs = prefs.getLong("powerMaxHoldMs", d.powerMaxHoldMs),
            overlayEnabled = prefs.getBoolean("overlayEnabled", d.overlayEnabled),
            overlayOnlyInGrok = prefs.getBoolean("overlayOnlyInGrok", d.overlayOnlyInGrok),
            haptics = prefs.getBoolean("haptics", d.haptics),
            lockVolume = prefs.getBoolean("lockVolume", d.lockVolume),
            overlayX = prefs.getInt("overlayX", d.overlayX),
            overlayY = prefs.getInt("overlayY", d.overlayY),
        )
    }

    private fun write(s: PttSettings) = prefs.edit {
        putBoolean("enabled", s.enabled)
        putString("trigger", s.trigger.name)
        putBoolean("volumeFallback", s.volumeFallback)
        putString("keyChoice", s.keyChoice.name)
        putString("muteLabel", s.muteLabel)
        putString("unmuteLabel", s.unmuteLabel)
        putString("muteViewId", s.muteViewId)
        putString("unmuteViewId", s.unmuteViewId)
        putString("voiceMarkers", s.voiceMarkers)
        putString("islandIds", s.islandIds)
        putBoolean("islandFallback", s.islandFallback)
        putLong("releaseDelayMs", s.releaseDelayMs)
        putLong("debounceMs", s.debounceMs)
        putLong("powerPressDelayMs", s.powerPressDelayMs)
        putBoolean("powerIgnoreWhenScreenOff", s.powerIgnoreWhenScreenOff)
        putLong("powerMaxHoldMs", s.powerMaxHoldMs)
        putBoolean("overlayEnabled", s.overlayEnabled)
        putBoolean("overlayOnlyInGrok", s.overlayOnlyInGrok)
        putBoolean("haptics", s.haptics)
        putBoolean("lockVolume", s.lockVolume)
        putInt("overlayX", s.overlayX)
        putInt("overlayY", s.overlayY)
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default
}
