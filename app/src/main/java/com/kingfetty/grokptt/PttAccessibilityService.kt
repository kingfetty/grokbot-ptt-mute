package com.kingfetty.grokptt

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Push-to-talk for Grok Bot voice chat: while a trigger (volume key, power key via Shizuku, or the
 * overlay button) is held, click Grok's "Unmute" control; on release click "Mute".
 */
class PttAccessibilityService : AccessibilityService() {

    companion object {
        const val ACTION_DUMP_UI = "com.kingfetty.grokptt.action.DUMP_UI"
        const val EXTRA_DELAY_MS = "delayMs"
        private const val RETRIES = 4
        private const val RETRY_MS = 120L

        @Volatile
        var instance: PttAccessibilityService? = null
            private set
    }

    enum class Source { VOLUME, POWER, OVERLAY }

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: OverlayController? = null

    // Cached from accessibility events so onKeyEvent can answer instantly (the system only waits
    // ~500 ms for a verdict; slower or `false` answers let the key through to the volume UI).
    @Volatile private var cachedGrokFg = false
    @Volatile private var cachedVoice = false
    @Volatile private var lastVoiceSeenAt = 0L
    private val capturedKeys = HashSet<Int>()
    private var repeatCount = 0
    private var volumeGuard: VolumeGuard? = null
    private var talkSource: Source? = null
    private var talking = false
    private var releasePending = false
    private var lastClickAt = 0L
    private var clickedUnmuteThisPress = false
    private var opGen = 0
    private var refreshPending = false

    // Power-key (Shizuku) press state
    private var powerDown = false
    private var powerDownAt = 0L
    private var powerArmed = false

    private val releaseRunnable = Runnable { doRelease() }
    private val powerStartRunnable = Runnable { if (powerDown && powerArmed) startTalking(Source.POWER) }
    private val maxHoldRunnable = Runnable {
        if (talking && talkSource == Source.POWER) {
            PttLog.w("Power held longer than max hold; auto-muting")
            powerArmed = false
            stopTalking(immediate = true)
        }
    }

    private val dumpReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scheduleDump(intent.getLongExtra(EXTRA_DELAY_MS, 0L))
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        PttPrefs.init(this)
        instance = this
        overlay = OverlayController(this)
        volumeGuard = VolumeGuard(this)
        // Exported on purpose so `adb shell am broadcast -a com.kingfetty.grokptt.action.DUMP_UI` works.
        // It only writes a UI dump into this app's own files dir.
        ContextCompat.registerReceiver(this, dumpReceiver, IntentFilter(ACTION_DUMP_UI), ContextCompat.RECEIVER_EXPORTED)
        PttState.update { it.copy(serviceConnected = true) }
        PttLog.i("Accessibility service connected")
        scope.launch {
            PttPrefs.flow.collect {
                overlay?.applySettings(it)
                updateOverlayVisibility()
                PowerKeyMonitor.sync(this@PttAccessibilityService)
            }
        }
        refreshState()
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(dumpReceiver) } catch (_: Exception) {}
        overlay?.remove()
        overlay = null
        volumeGuard?.shutdown()
        volumeGuard = null
        PttState.update { it.copy(serviceConnected = false, voiceDetected = false, talking = false, grokForeground = false) }
        PowerKeyMonitor.sync(this)
        PttLog.i("Accessibility service destroyed")
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            // Window switches must reach the key cache immediately.
            if (event.packageName?.toString() != GrokUi.GROK_PACKAGE && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                cachedGrokFg = false
            }
            handler.post { refreshState() }
            return
        }
        // Coalesce frequent content changes (Grok only) into one refresh every ~250 ms.
        if (event.packageName?.toString() == GrokUi.GROK_PACKAGE && !refreshPending) {
            refreshPending = true
            handler.postDelayed({ refreshPending = false; refreshState() }, 250)
        }
    }

    // ---------------------------------------------------------------- keys

    /**
     * Must answer instantly from cached state. The decision made on ACTION_DOWN is remembered per
     * keycode so every repeat and the matching ACTION_UP are consumed too, whatever changed since.
     * All real work (clicking, logging) is posted to the handler.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_POWER) {
            handler.post { PttLog.w("Unexpected: KEYCODE_POWER reached onKeyEvent (action=${event.action}). Please report!") }
            return false
        }
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val s = PttPrefs.current
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (code in capturedKeys) { // auto-repeat (or duplicate DOWN) of a captured key
                    repeatCount++
                    return true
                }
                val wanted = s.enabled && s.volumeActive() && s.keyChoice.matches(code)
                if (!wanted) return false
                val voice = cachedVoice || (cachedGrokFg && SystemClock.uptimeMillis() - lastVoiceSeenAt < 2000)
                if (!voice) {
                    handler.post { PttLog.i("Volume key ${KeyEvent.keyCodeToString(code)} NOT consumed: Grok voice UI not detected (fg=$cachedGrokFg)") }
                    return false
                }
                capturedKeys.add(code)
                repeatCount = 0
                handler.post { onVolumeKeyDown(code) }
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (capturedKeys.remove(code)) {
                    handler.post { onVolumeKeyUp(code) }
                    return true
                }
                return false
            }
        }
        return false
    }

    private fun onVolumeKeyDown(code: Int) {
        val s = PttPrefs.current
        PttLog.i("Volume key ${KeyEvent.keyCodeToString(code)} DOWN consumed -> talk")
        if (s.lockVolume) volumeGuard?.begin("key down")
        startTalking(Source.VOLUME)
    }

    private fun onVolumeKeyUp(code: Int) {
        PttLog.i("Volume key ${KeyEvent.keyCodeToString(code)} UP consumed -> mute (held; $repeatCount repeat(s) consumed)")
        stopTalking()
        if (PttPrefs.current.lockVolume) {
            // Let the release delay + mute click finish, then verify volumes.
            handler.postDelayed({ volumeGuard?.end() }, PttPrefs.current.releaseDelayMs.coerceAtLeast(0) + 50)
        }
    }

    /** Called on the main thread by [PowerKeyMonitor] for each KEY_POWER DOWN/UP seen by getevent. */
    fun onPowerKey(down: Boolean) {
        val s = PttPrefs.current
        if (down) {
            if (powerDown) return
            powerDown = true
            powerDownAt = SystemClock.uptimeMillis()
            powerArmed = false
            if (!s.enabled || s.trigger != TriggerMode.POWER_SHIZUKU) return
            val pm = getSystemService(PowerManager::class.java)
            if (s.powerIgnoreWhenScreenOff && pm != null && !pm.isInteractive) {
                PttLog.i("Power DOWN ignored: screen was off (this press wakes the phone)")
                return
            }
            if (!GrokUi.isVoiceScreen(grokRoots(), s)) {
                PttLog.i("Power DOWN ignored: Grok voice UI not visible")
                return
            }
            powerArmed = true
            if (s.powerPressDelayMs > 0) handler.postDelayed(powerStartRunnable, s.powerPressDelayMs)
            else startTalking(Source.POWER)
            if (s.powerMaxHoldMs > 0) handler.postDelayed(maxHoldRunnable, s.powerMaxHoldMs)
        } else {
            if (!powerDown) return
            powerDown = false
            handler.removeCallbacks(powerStartRunnable)
            handler.removeCallbacks(maxHoldRunnable)
            val held = SystemClock.uptimeMillis() - powerDownAt
            if (!powerArmed) return
            powerArmed = false
            if (talking && talkSource == Source.POWER) {
                PttLog.i("Power UP after ${held}ms")
                stopTalking()
            } else {
                PttLog.i("Power UP after ${held}ms (released before press delay; nothing clicked)")
            }
        }
    }

    // ------------------------------------------------------------- overlay

    fun onOverlayPress() {
        val s = PttPrefs.current
        if (!s.enabled) { PttLog.i("Overlay press ignored: PTT disabled"); return }
        if (!GrokUi.isVoiceScreen(grokRoots(), s)) { PttLog.w("Overlay press: Grok voice UI not visible"); return }
        startTalking(Source.OVERLAY)
    }

    fun onOverlayRelease(cancelled: Boolean) {
        if (talking && talkSource == Source.OVERLAY) stopTalking(immediate = cancelled)
    }

    // ------------------------------------------------------------ talking

    private fun startTalking(source: Source) {
        if (releasePending) {
            // Re-pressed during the release delay: just stay unmuted.
            handler.removeCallbacks(releaseRunnable)
            releasePending = false
            talkSource = source
            PttLog.i("Re-press during release delay; staying unmuted")
            return
        }
        if (talking) return
        val s = PttPrefs.current
        val now = SystemClock.uptimeMillis()
        if (now - lastClickAt < s.debounceMs) {
            PttLog.i("Press debounced (${now - lastClickAt}ms since last click)")
            return
        }
        talking = true
        talkSource = source
        clickedUnmuteThisPress = false
        haptic()
        PttState.update { it.copy(talking = true) }
        overlay?.setTalking(true)
        setMuted(false, 0, ++opGen)
    }

    private fun stopTalking(immediate: Boolean = false) {
        if (!talking || releasePending) return
        val delay = if (immediate) 0L else PttPrefs.current.releaseDelayMs.coerceAtLeast(0)
        releasePending = true
        handler.postDelayed(releaseRunnable, delay)
    }

    private fun doRelease() {
        releasePending = false
        talking = false
        talkSource = null
        haptic()
        PttState.update { it.copy(talking = false) }
        overlay?.setTalking(false)
        setMuted(true, 0, ++opGen)
    }

    /** State-aware: press the control that gets us to [muted], or do nothing if already there. */
    private fun setMuted(muted: Boolean, attempt: Int, gen: Int) {
        if (gen != opGen) return // superseded by a newer press/release
        val s = PttPrefs.current
        val roots = grokRoots()
        if (roots.isEmpty()) {
            PttLog.w("No Grok Bot window found on screen")
            return
        }
        val wantLabel = if (muted) s.muteLabel else s.unmuteLabel
        val otherLabel = if (muted) s.unmuteLabel else s.muteLabel
        val wantId = if (muted) s.muteViewId else s.unmuteViewId
        val otherId = if (muted) s.unmuteViewId else s.muteViewId

        val target = GrokUi.findControl(roots, wantLabel, otherLabel, wantId)
        if (target != null) {
            val since = SystemClock.uptimeMillis() - lastClickAt
            if (since < s.debounceMs) {
                // Don't drop a release; wait until the debounce window has passed.
                handler.postDelayed({ setMuted(muted, attempt, gen) }, s.debounceMs - since)
                return
            }
            val how = click(target.node)
            if (how != null) {
                lastClickAt = SystemClock.uptimeMillis()
                if (!muted) clickedUnmuteThisPress = true
                PttLog.i("Clicked '$wantLabel' [${target.how}] via $how")
                handler.postDelayed({ refreshState() }, 300)
            } else {
                PttLog.w("Found '$wantLabel' [${target.how}] but click and tap both failed")
            }
            return
        }

        val opposite = GrokUi.findControl(roots, otherLabel, wantLabel, otherId)
        // Right after we clicked Unmute the label may not have flipped yet, so retry before concluding.
        val maybeStale = muted && clickedUnmuteThisPress
        if (opposite != null && (!maybeStale || attempt >= RETRIES)) {
            PttLog.i("Already ${if (muted) "muted" else "unmuted"} (only '$otherLabel' visible); nothing to do")
            return
        }
        if (opposite == null && attempt == 0 && s.islandFallback) {
            val island = GrokUi.findAnyId(roots, s.islandIdList())
            if (island != null && click(island.node) != null) {
                PttLog.i("Neither label visible; tapped voice island [${island.how}] to expand, retrying")
                handler.postDelayed({ setMuted(muted, 1, gen) }, 350)
                return
            }
        }
        if (attempt < RETRIES) {
            handler.postDelayed({ setMuted(muted, attempt + 1, gen) }, RETRY_MS)
            return
        }
        PttLog.w("'$wantLabel' control not found after ${RETRIES + 1} tries. Run 'Dump Grok UI' and adjust labels.")
    }

    /** ACTION_CLICK on the node or nearest clickable ancestor; else a gesture tap at its centre. */
    private fun click(node: AccessibilityNodeInfo): String? {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 8) {
            if (n.isClickable && n.isEnabled) {
                if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return if (depth == 0) "ACTION_CLICK" else "ACTION_CLICK on ancestor +$depth"
                }
                break
            }
            n = n.parent
            depth++
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return null
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return if (dispatchGesture(gesture, null, null)) "gesture tap @${r.centerX()},${r.centerY()}" else null
    }

    // -------------------------------------------------------------- state

    fun grokRoots(): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == GrokUi.GROK_PACKAGE) out.add(r)
            }
        } catch (e: Exception) {
            PttLog.e("Reading windows failed", e)
        }
        if (out.isEmpty()) {
            rootInActiveWindow?.let { if (it.packageName?.toString() == GrokUi.GROK_PACKAGE) out.add(it) }
        }
        return out
    }

    fun isGrokForeground(): Boolean {
        if (rootInActiveWindow?.packageName?.toString() == GrokUi.GROK_PACKAGE) return true
        return try {
            windows.any { w ->
                w.type == AccessibilityWindowInfo.TYPE_APPLICATION && (w.isActive || w.isFocused) &&
                    w.root?.packageName?.toString() == GrokUi.GROK_PACKAGE
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun refreshState() {
        val s = PttPrefs.current
        val roots = grokRoots()
        val fg = isGrokForeground()
        val voice = GrokUi.isVoiceScreen(roots, s)
        val mute = if (voice) GrokUi.inferMuteState(roots, s) else MuteState.UNKNOWN
        cachedGrokFg = fg
        cachedVoice = voice
        if (voice) lastVoiceSeenAt = SystemClock.uptimeMillis()
        PttState.update { it.copy(grokForeground = fg, voiceDetected = voice, muteState = mute) }
        updateOverlayVisibility(fg)
    }

    private fun updateOverlayVisibility(fg: Boolean = isGrokForeground()) {
        val s = PttPrefs.current
        overlay?.setVisible(s.overlayEnabled && (!s.overlayOnlyInGrok || fg))
    }

    @SuppressLint("MissingPermission")
    private fun haptic() {
        if (!PttPrefs.current.haptics) return
        try {
            val vib: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vib?.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            PttLog.e("Haptic failed", e)
        }
    }

    // --------------------------------------------------------------- dump

    fun scheduleDump(delayMs: Long) {
        PttLog.i(if (delayMs > 0) "Grok UI dump in ${delayMs / 1000.0}s - switch to Grok voice chat now" else "Dumping Grok UI")
        handler.postDelayed({ dumpGrokUi() }, delayMs.coerceAtLeast(0))
    }

    fun dumpGrokUi(): File? {
        val sb = StringBuilder()
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        sb.append("GrokBot PTT Mute UI dump @ $ts\n")
        sb.append("activeWindowPackage=${rootInActiveWindow?.packageName}\n")
        var grokWindows = 0
        try {
            for (w in windows) {
                val root = w.root
                val pkg = root?.packageName?.toString()
                sb.append("\n== window id=${w.id} type=${w.type} layer=${w.layer} active=${w.isActive} " +
                    "focused=${w.isFocused} title=${w.title} pkg=$pkg\n")
                if (root != null && pkg == GrokUi.GROK_PACKAGE) {
                    grokWindows++
                    GrokUi.dumpTree(root, sb)
                }
            }
        } catch (e: Exception) {
            sb.append("error reading windows: $e\n")
        }
        if (grokWindows == 0) {
            val active = rootInActiveWindow
            if (active?.packageName?.toString() == GrokUi.GROK_PACKAGE) {
                grokWindows++
                sb.append("\n== rootInActiveWindow\n")
                GrokUi.dumpTree(active, sb)
            } else {
                sb.append("\n(no ${GrokUi.GROK_PACKAGE} window on screen)\n")
            }
        }
        val s = PttPrefs.current
        val roots = grokRoots()
        sb.append("\nvoiceDetected=${GrokUi.isVoiceScreen(roots, s)} muteState=${GrokUi.inferMuteState(roots, s)}\n")

        val text = sb.toString()
        text.lineSequence().forEach { android.util.Log.i(PttLog.TAG, "dump| $it") }
        return try {
            val dir = File(getExternalFilesDir(null), "dumps").apply { mkdirs() }
            val file = File(dir, "grok-ui-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt")
            file.writeText(text)
            PttLog.i("UI dump: $grokWindows Grok window(s) -> ${file.absolutePath}")
            PttState.update { it.copy(lastDumpPath = file.absolutePath) }
            file
        } catch (e: Exception) {
            PttLog.e("Writing dump failed", e)
            null
        }
    }
}
