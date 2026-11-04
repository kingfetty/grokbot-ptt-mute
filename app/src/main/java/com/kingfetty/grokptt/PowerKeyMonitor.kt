package com.kingfetty.grokptt

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

/**
 * App-side manager for the Shizuku-backed power key monitor. Tracks Shizuku availability and
 * permission, binds [PowerKeyUserService] when Trigger = Power, and forwards DOWN/UP to the
 * accessibility service on the main thread.
 */
object PowerKeyMonitor {
    enum class Status(val label: String) {
        NOT_RUNNING("Shizuku not running / not installed"),
        TOO_OLD("Shizuku too old (need v11+)"),
        NO_PERMISSION("Shizuku permission not granted"),
        READY("Shizuku ready (monitor idle)"),
        STARTING("Starting power-key monitor..."),
        MONITORING("Listening for power key"),
        ERROR("Monitor error"),
    }

    data class Info(val status: Status = Status.NOT_RUNNING, val uid: Int? = null, val detail: String = "")

    private const val REQUEST_CODE = 4711
    private val handler = Handler(Looper.getMainLooper())
    private val _info = MutableStateFlow(Info())
    val info: StateFlow<Info> = _info.asStateFlow()

    private lateinit var appContext: Context
    private var service: IPowerKeyService? = null
    private var bound = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(appContext.packageName, PowerKeyUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("powerkey")
            .tag("grokptt-powerkey")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val callback = object : IPowerKeyCallback.Stub() {
        override fun onPowerKey(down: Boolean, rawLine: String?) {
            handler.post {
                PttLog.i("KEY_POWER ${if (down) "DOWN" else "UP"} (getevent)")
                PttAccessibilityService.instance?.onPowerKey(down)
                    ?: PttLog.w("Power key seen but accessibility service is not connected")
            }
        }

        override fun onStatus(message: String?) {
            handler.post { PttLog.i("Shizuku: $message") }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) {
                set(Status.ERROR, "User service binder dead")
                return
            }
            val svc = IPowerKeyService.Stub.asInterface(binder)
            service = svc
            val ok = try { svc.start(callback) } catch (e: Exception) { PttLog.e("start() failed", e); false }
            set(if (ok) Status.MONITORING else Status.ERROR, if (ok) "" else "getevent did not start")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            PttLog.w("Shizuku user service disconnected")
            refresh()
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        Shizuku.addBinderReceivedListenerSticky({ refresh(); sync(appContext) }, handler)
        Shizuku.addBinderDeadListener({ service = null; bound = false; refresh() }, handler)
        Shizuku.addRequestPermissionResultListener({ code, result ->
            if (code == REQUEST_CODE) {
                PttLog.i("Shizuku permission ${if (result == PackageManager.PERMISSION_GRANTED) "granted" else "denied"}")
                refresh(); sync(appContext)
            }
        }, handler)
        refresh()
    }

    private fun set(status: Status, detail: String = "") {
        val uid = if (Shizuku.pingBinder()) runCatching { Shizuku.getUid() }.getOrNull() else null
        _info.value = Info(status, uid, detail)
    }

    private fun hasPermission(): Boolean =
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    fun refresh() {
        when {
            !Shizuku.pingBinder() -> set(Status.NOT_RUNNING)
            Shizuku.isPreV11() -> set(Status.TOO_OLD)
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> set(Status.NO_PERMISSION)
            bound && service != null -> set(Status.MONITORING)
            bound -> set(Status.STARTING)
            else -> set(Status.READY)
        }
    }

    fun requestPermission() {
        when {
            !Shizuku.pingBinder() -> PttLog.w("Shizuku is not running; start it in the Shizuku app first")
            Shizuku.isPreV11() -> PttLog.w("Shizuku is too old")
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> PttLog.i("Shizuku permission already granted")
            else -> Shizuku.requestPermission(REQUEST_CODE)
        }
        refresh()
    }

    /** Bind or unbind the getevent monitor to match settings and accessibility-service state. */
    fun sync(@Suppress("UNUSED_PARAMETER") context: Context) {
        if (!::appContext.isInitialized) return
        val s = PttPrefs.current
        val want = s.enabled && s.trigger == TriggerMode.POWER_SHIZUKU && PttAccessibilityService.instance != null
        try {
            if (want && !bound && hasPermission()) {
                bound = true
                set(Status.STARTING)
                Shizuku.bindUserService(userServiceArgs, connection)
            } else if (!want && bound) {
                try { service?.stop() } catch (_: Exception) {}
                Shizuku.unbindUserService(userServiceArgs, connection, true)
                service = null
                bound = false
                PttLog.i("Power-key monitor stopped")
                refresh()
            }
        } catch (e: Exception) {
            bound = false
            PttLog.e("Shizuku bind/unbind failed", e)
            set(Status.ERROR, e.message ?: "")
        }
    }
}
