package com.elio.lifearchive

import android.content.Context
import android.graphics.Rect
import android.hardware.input.InputManager
import android.os.*
import android.view.*
import kotlin.math.sqrt

internal class CompanionWindowLayout(
    private val params: WindowManager.LayoutParams,
    private val wm: WindowManager,
    private val dp: (Int) -> Int,
) {
    fun positionAuxiliary(view: View, layout: WindowManager.LayoutParams): Boolean {
        val bounds = safeBounds()
        if (view is CompanionOverlayChat && view.isAttachedToWindow) {
            val visible = Rect(); view.getWindowVisibleDisplayFrame(visible)
            if (visible.height() > dp(160)) bounds.bottom = minOf(bounds.bottom, visible.bottom)
        }
        val h = view.height.takeIf { it > 0 } ?: view.measuredHeight
        val right = params.x + params.width + dp(8)
        val left = params.x - layout.width - dp(8)
        val fitsRight = right + layout.width <= bounds.right
        val fitsLeft = left >= bounds.left
        val x = if (fitsRight) right else if (fitsLeft) left else params.x + params.width / 2 - layout.width / 2
        val y = if (fitsRight || fitsLeft) params.y + dp(8)
            else if (params.y - h - dp(8) >= bounds.top) params.y - h - dp(8)
            else params.y + params.height + dp(8)
        val point = overlayPlacement(x, y, layout.width, h, bounds, false)
        val changed = layout.x != point.x || layout.y != point.y
        layout.x = point.x; layout.y = point.y
        return changed
    }

    fun safeBounds(): Rect = if (Build.VERSION.SDK_INT >= 30) {
        val metrics = wm.currentWindowMetrics
        val inset = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        Rect(inset.left, inset.top, metrics.bounds.width() - inset.right, metrics.bounds.height() - inset.bottom)
    } else {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        Rect(0, dp(24), metrics.widthPixels, metrics.heightPixels - dp(24))
    }
}

internal fun companionWindowParams(focusable: Boolean) = WindowManager.LayoutParams(
    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH),
    android.graphics.PixelFormat.TRANSLUCENT,
).apply { gravity = Gravity.TOP or Gravity.START }

internal fun WindowManager.LayoutParams.applyCompanionOverlayTouchMode(
    passthrough: Boolean,
    maximumOpacity: Float,
    sharesOpacity: Boolean,
) {
    val notTouchable = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    if (passthrough) {
        flags = flags or notTouchable
        // 系统按 1 - (1 - alpha1) * (1 - alpha2) 合成窗口遮挡度。向上留出透明度舍入余量。
        alpha = if (sharesOpacity && maximumOpacity < 1f) {
            (1f - Math.nextUp(sqrt(1f - maximumOpacity))).coerceAtLeast(0f)
        } else {
            maximumOpacity
        }
    } else {
        flags = flags and notTouchable.inv()
        alpha = 1f
    }
}

internal fun Context.maximumOverlayTouchOpacity(): Float =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
    } else {
        1f
    }
