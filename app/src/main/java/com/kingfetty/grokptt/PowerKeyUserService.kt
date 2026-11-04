package com.kingfetty.grokptt

import android.content.Context
import android.os.RemoteException
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Runs inside a Shizuku "user service" process with the shell uid (2000), which is in the `input`
 * group and may read /dev/input. It runs `getevent -ql` and forwards KEY_POWER DOWN/UP lines.
 * Nothing here is reachable from other apps; Shizuku only binds it for this package.
 */
class PowerKeyUserService : IPowerKeyService.Stub {
    constructor() : super()

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : super()

    private val lock = Any()
    @Volatile private var process: Process? = null
    private var reader: Thread? = null
    private val powerRegex = Regex("""EV_KEY\s+KEY_POWER\s+(DOWN|UP)\b""")

    override fun destroy() {
        stopInternal()
        exitProcess(0)
    }

    override fun exit() = destroy()

    override fun stop() = stopInternal()

    override fun isRunning(): Boolean = process?.isAlive == true

    override fun start(callback: IPowerKeyCallback): Boolean = synchronized(lock) {
        stopInternal()
        try {
            val p = ProcessBuilder("getevent", "-ql").redirectErrorStream(true).start()
            process = p
            reader = Thread({ readLoop(p, callback) }, "getevent-reader").apply { isDaemon = true; start() }
            safe { callback.onStatus("getevent started as uid ${android.os.Process.myUid()}") }
            true
        } catch (e: Exception) {
            safe { callback.onStatus("getevent failed to start: ${e.javaClass.simpleName}: ${e.message}") }
            false
        }
    }

    private fun readLoop(p: Process, cb: IPowerKeyCallback) {
        var otherNotes = 0
        try {
            BufferedReader(InputStreamReader(p.inputStream)).use { br ->
                while (true) {
                    val line = br.readLine() ?: break
                    val m = powerRegex.find(line)
                    if (m != null) {
                        if (!safe { cb.onPowerKey(m.groupValues[1] == "DOWN", line.trim()) }) break
                    } else if (otherNotes < 5 && (line.contains("denied", true) || line.contains("error", true))) {
                        otherNotes++
                        safe { cb.onStatus("getevent: ${line.trim()}") }
                    }
                }
            }
            safe { cb.onStatus("getevent exited (code ${runCatching { p.waitFor() }.getOrNull()})") }
        } catch (e: Exception) {
            safe { cb.onStatus("getevent reader stopped: ${e.message}") }
        }
    }

    private fun stopInternal() = synchronized(lock) {
        process?.destroy()
        process = null
        reader?.interrupt()
        reader = null
    }

    /** Returns false if the app side is gone (then we stop reading). */
    private inline fun safe(block: () -> Unit): Boolean = try {
        block(); true
    } catch (_: RemoteException) {
        stopInternal(); false
    }
}
