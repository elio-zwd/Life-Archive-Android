package com.elio.lifearchive

import android.content.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*
import androidx.compose.ui.graphics.toArgb
import com.elio.lifearchive.core.designsystem.DocumentPalette
import com.elio.lifearchive.core.designsystem.colors
import com.elio.lifearchive.domain.pet.*
import kotlin.math.roundToInt

internal class CompanionOverlayMenus(
    private val context: Context,
    private val palette: DocumentPalette,
) {
    fun menu(
        chat: () -> Unit,
        size: () -> Unit,
        passthrough: () -> Unit,
        mute: () -> Unit,
        settings: () -> Unit,
        stop: () -> Unit,
    ): View {
        val body = card()
        menuItem(body, "聊天", chat)
        menuItem(body, "调整大小", size)
        menuItem(body, "立即进入穿透", passthrough)
        menuItem(body, "安静一小时", mute)
        menuItem(body, "陪伴设置", settings)
        menuItem(body, "关闭桌面陪伴", stop)
        return body
    }

    fun size(
        heightFraction: Float,
        onTouch: () -> Unit,
        onPreview: (Float) -> Unit,
        onSave: (SeekBar) -> Unit,
        onDone: () -> Unit,
    ): View {
        val body = card()
        val value = TextView(context).apply { textSize = 14f; setTextColor(palette.colors.ink.toArgb()) }
        body.addView(value)
        val slider = SeekBar(context).apply { max = 25; progress = ((heightFraction - .15f) * 100).roundToInt() }
        fun updateLabel(progress: Int) { value.text = "角色大小 · " + (progress + 15) + "%" }
        updateLabel(slider.progress)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabel(progress)
                if (fromUser) { onTouch(); onPreview((progress + 15) / 100f) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = onTouch()
            override fun onStopTrackingTouch(seekBar: SeekBar?) = onSave(slider)
        })
        body.addView(slider)
        menuItem(body, "完成", onDone)
        return body
    }

    fun settings(
        settings: OverlaySettings,
        onChange: ((OverlaySettings) -> OverlaySettings) -> Unit,
        onSaveQuietHours: (NumberPicker, NumberPicker) -> Unit,
        onOpen: () -> Unit,
    ): View {
        val body = card()
        menuItem(body, (if (settings.autoPassthrough) "✓ " else "") + "5 秒无操作自动穿透") {
            onChange { it.copy(autoPassthrough = !it.autoPassthrough) }
        }
        menuItem(body, (if (settings.autoWalk) "✓ " else "") + "支持时自动横向走动") {
            onChange { it.copy(autoWalk = !it.autoWalk) }
        }
        GreetingMode.entries.forEach { mode ->
            menuItem(body, (if (settings.greetingMode == mode) "✓ " else "") + when (mode) {
                GreetingMode.OFF -> "关闭主动发言"; GreetingMode.LOCAL -> "本地短句"; GreetingMode.LOCAL_AI -> "本地＋AI"
            }) { onChange { it.copy(greetingMode = mode) } }
        }
        val quiet = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val start = NumberPicker(context).apply { minValue = 0; maxValue = 23; value = settings.quietStartHour; contentDescription = "安静开始小时"; descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS }
        val end = NumberPicker(context).apply { minValue = 0; maxValue = 23; value = settings.quietEndHour; contentDescription = "安静结束小时"; descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS }
        quiet.addView(start, LinearLayout.LayoutParams(0, dp(110), 1f))
        quiet.addView(TextView(context).apply { text = "至"; setTextColor(palette.colors.ink.toArgb()) })
        quiet.addView(end, LinearLayout.LayoutParams(0, dp(110), 1f))
        body.addView(TextView(context).apply { text = "安静时段（小时，相同表示关闭）"; textSize = 12f; setTextColor(palette.colors.muted.toArgb()) })
        body.addView(quiet)
        menuItem(body, "保存安静时段") { onSaveQuietHours(start, end) }
        menuItem(body, "打开伙伴设置", onOpen)
        return body
    }

    fun bubble(text: String) = TextView(context).apply {
        this.text = text; textSize = 14f; maxLines = 3; setTextColor(palette.colors.ink.toArgb())
        setPadding(dp(13), dp(10), dp(13), dp(10)); background = rounded(18); alpha = 0f
    }

    private fun card() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)); background = rounded(20) }
    private fun menuItem(parent: LinearLayout, title: String, action: () -> Unit) {
        parent.addView(TextView(context).apply {
            text = title; textSize = 14f; setTextColor(palette.colors.ink.toArgb())
            setPadding(dp(10), dp(10), dp(10), dp(10)); isClickable = true; isFocusable = true
            contentDescription = title; setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1, -2))
    }
    private fun rounded(radius: Int) = GradientDrawable().apply {
        setColor(palette.colors.background.toArgb()); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), palette.colors.line.toArgb())
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
}
