package com.kingfetty.grokptt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Belt-and-braces: while a volume key is held as PTT, remember the stream volumes and put them back
 * if anything (OEM window manager, media session service, ...) changed them anyway.
 * AudioManager.setStreamVolume on VOICE_CALL / MUSIC needs no permission (only RING/NOTIFICATION
 * changes can be refused under Do Not Disturb, so those streams are deliberately not touched).
 */
class VolumeGuard(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val streams = intArrayOf(AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_MUSIC)
    private val snapshot = HashMap<Int, Int>()
    private var active = false
    private var reverts = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val stream = intent.getIntExtra(EXTRA_STREAM_TYPE, -1)
            val want = snapshot[stream] ?: return
            val now = intent.getIntExtra(EXTRA_STREAM_VALUE, -1)
            if (now != want && now >= 0) {
                PttLog.w("Volume changed during PTT hold: ${name(stream)} $want -> $now; reverting")
                restore("broadcast")
            }
        }
    }
    private val lateRestore = Runnable { restore("post-release check") }
    private val stopRunnable = Runnable { stopListening() }

    fun begin(reason: String) {
        handler.removeCallbacks(lateRestore); handler.removeCallbacks(stopRunnable)
        snapshot.clear()
        for (s in streams) snapshot[s] = try { am.getStreamVolume(s) } catch (_: Exception) { continue }
        reverts = 0
        PttLog.i("Volume lock ($reason): mode=${modeName(am.mode)} snapshot ${describe()}")
        if (!active) {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_VOLUME_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            active = true
        }
    }

    /** Call after the key is released: restore now, again shortly after, then stop listening. */
    fun end() {
        if (!active) return
        restore("release")
        handler.postDelayed(lateRestore, 250)
        handler.postDelayed(stopRunnable, 600)
    }

    fun shutdown() {
        handler.removeCallbacks(lateRestore); handler.removeCallbacks(stopRunnable)
        stopListening()
    }

    private fun stopListening() {
        if (!active) return
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        active = false
        PttLog.i("Volume lock released: now ${describe()}" + if (reverts > 0) " ($reverts revert(s))" else " (no changes seen)")
    }

    private fun restore(why: String) {
        for ((s, v) in snapshot) {
            try {
                val cur = am.getStreamVolume(s)
                if (cur != v) {
                    am.setStreamVolume(s, v, 0)
                    reverts++
                    PttLog.i("Volume restored ($why): ${name(s)} $cur -> $v")
                }
            } catch (e: SecurityException) {
                PttLog.w("Cannot restore ${name(s)} volume (policy access): ${e.message}")
            } catch (e: Exception) {
                PttLog.e("Restore ${name(s)} failed", e)
            }
        }
    }

    private fun describe() = snapshot.entries.joinToString { "${name(it.key)}=${runCatching { am.getStreamVolume(it.key) }.getOrNull()} (was ${it.value})" }

    companion object {
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        fun name(s: Int) = when (s) { AudioManager.STREAM_VOICE_CALL -> "VOICE_CALL"; AudioManager.STREAM_MUSIC -> "MUSIC"; else -> "stream$s" }
        fun modeName(m: Int) = when (m) {
            AudioManager.MODE_NORMAL -> "NORMAL"; AudioManager.MODE_RINGTONE -> "RINGTONE"
            AudioManager.MODE_IN_CALL -> "IN_CALL"; AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            else -> "mode$m"
        }
    }
}
