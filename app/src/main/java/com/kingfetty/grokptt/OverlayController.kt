package com.kingfetty.grokptt

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating PTT button drawn with TYPE_ACCESSIBILITY_OVERLAY (no SYSTEM_ALERT_WINDOW needed).
 * The small grip on top drags; the round button is press-and-hold to talk.
 */
class OverlayController(private val service: PttAccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private var button: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var attached = false
    private var holding = false

    private fun dp(v: Int) = (v * density).roundToInt()

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun build() {
        if (root != null) return
        val s = PttPrefs.current
        val grip = TextView(service).apply {
            text = "⠿"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 14f
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0x99000000.toInt()) }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(20)).apply { bottomMargin = dp(4) }
            contentDescription = "Drag PTT button"
        }
        val btn = TextView(service).apply {
            text = "PTT"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68))
            contentDescription = "Hold to talk in Grok Bot"
        }
        val layout = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(grip)
            addView(btn)
        }
        root = layout
        button = btn
        setTalking(false)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = s.overlayX
            y = s.overlayY
        }

        var startX = 0f; var startY = 0f; var origX = 0; var origY = 0
        grip.setOnTouchListener { _, e ->
            val p = params ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = e.rawX; startY = e.rawY; origX = p.x; origY = p.y }
                MotionEvent.ACTION_MOVE -> {
                    p.x = origX + (e.rawX - startX).roundToInt()
                    p.y = origY + (e.rawY - startY).roundToInt()
                    if (attached) wm.updateViewLayout(layout, p)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (abs(e.rawX - startX) > 2 || abs(e.rawY - startY) > 2) {
                        PttPrefs.update { it.copy(overlayX = p.x, overlayY = p.y) }
                    }
                }
            }
            true
        }
        btn.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { holding = true; service.onOverlayPress() }
                MotionEvent.ACTION_UP -> { holding = false; service.onOverlayRelease(cancelled = false) }
                MotionEvent.ACTION_CANCEL -> { holding = false; service.onOverlayRelease(cancelled = true) }
            }
            true
        }
    }

    fun applySettings(s: PttSettings) {
        val p = params ?: return
        if (p.x != s.overlayX || p.y != s.overlayY) {
            p.x = s.overlayX; p.y = s.overlayY
            if (attached) root?.let { wm.updateViewLayout(it, p) }
        }
    }

    fun setVisible(visible: Boolean) {
        if (visible == attached) return
        if (!visible && holding) return // never yank the button out from under a finger
        try {
            if (visible) {
                build()
                wm.addView(root, params)
                attached = true
            } else {
                wm.removeView(root)
                attached = false
            }
        } catch (e: Exception) {
            PttLog.e("Overlay ${if (visible) "show" else "hide"} failed", e)
        }
    }

    fun setTalking(talking: Boolean) {
        val b = button ?: return
        b.text = if (talking) "TALK" else "PTT"
        b.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (talking) 0xFFE53935.toInt() else 0xCC37474F.toInt())
            setStroke(dp(3), if (talking) Color.WHITE else 0x66FFFFFF)
        }
        b.scaleX = if (talking) 1.12f else 1f
        b.scaleY = b.scaleX
        b.visibility = View.VISIBLE
    }

    fun remove() {
        if (attached) try { wm.removeView(root) } catch (_: Exception) {}
        attached = false
    }
}
