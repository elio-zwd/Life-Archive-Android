package com.elio.lifearchive

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.compose.ui.graphics.toArgb
import com.elio.lifearchive.core.designsystem.DocumentPalette
import com.elio.lifearchive.core.designsystem.colors
import com.elio.lifearchive.core.live2d.Live2DModelCatalog
import com.elio.lifearchive.core.live2d.Live2DModelMetrics
import com.elio.lifearchive.core.live2d.Live2DModelSource
import com.elio.lifearchive.core.live2d.Live2DModelSpec
import com.elio.lifearchive.core.preferences.*
import com.elio.lifearchive.domain.pet.*
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 服务只管理系统窗口；聊天和主动问候分别通过伙伴公开接口提交。 */
@AndroidEntryPoint
class CompanionOverlayService : Service() {
    @Inject lateinit var repositoryProvider: Provider<CompanionRepository>
    @Inject internal lateinit var life: LifeRuntimeAccess
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager
    private var sensorManager: SensorManager? = null
    private var panel: CompanionOverlayPanel? = null
    private var repository: CompanionRepository? = null
    private var gesture: CompanionTouchGesture? = null
    private var auxiliary: View? = null
    private var chat: CompanionOverlayChat? = null
    private var dismissJob: Job? = null
    private var greetingJob: Job? = null
    private var passthroughJob: Job? = null
    private var draftWrite: Job? = null
    private var draftVersion = 0L
    private var sending = false
    private var palette = DocumentPalette.BLUE
    private var pref: UserPreferences? = null
    private var lastSettings: OverlaySettings? = null
    private var modelMetrics = Live2DModelMetrics()
    private var passthrough = false
    private var shakeRegistered = false
    private var lastShakeAt = 0L
    private var initialized = false
    private var dragging = false
    private var dragStartX = 0
    private var dragStartY = 0
    private var lastInteraction = 0L
    private var lastReaction = 0L
    private var lastTouchBubble = 0L
    private var lastTouchTrigger: CompanionTrigger? = null
    private var currentCue = ""
    private var orientation = Configuration.ORIENTATION_UNDEFINED
    private var roleBounds = Rect()
    private val params = windowParams(false)
    private val maximumTouchOpacity by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        } else {
            1f
        }
    }

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!passthrough || !unlocked()) return
            val gx = event.values[0] / SensorManager.GRAVITY_EARTH
            val gy = event.values[1] / SensorManager.GRAVITY_EARTH
            val gz = event.values[2] / SensorManager.GRAVITY_EARTH
            val gForce = sqrt((gx * gx + gy * gy + gz * gz).toDouble()).toFloat()
            val now = SystemClock.elapsedRealtime()
            if (gForce >= SHAKE_G_THRESHOLD && now - lastShakeAt > 1_200L) {
                lastShakeAt = now
                wakeFromPassthrough(showHint = true)
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                hideAuxiliary(); greetingJob?.cancel(); passthroughJob?.cancel(); gesture?.cancel()
                unregisterShake()
                panel?.visibility = View.INVISIBLE; panel?.model?.setActive(false)
                val now = System.currentTimeMillis()
                scope.launch { safeUpdate { it.copy(screenOffAt = now) } }
            } else if (unlocked()) {
                panel?.visibility = View.VISIBLE; panel?.model?.setActive(true)
                if (passthrough) registerShake() else scheduleAutoPassthrough()
                if (intent?.action == Intent.ACTION_USER_PRESENT) greet(CompanionTrigger.RETURN)
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        sensorManager = getSystemService(SensorManager::class.java)
        orientation = resources.configuration.orientation
        val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopAfterDraft(); return START_NOT_STICKY }
        if (intent?.action == WAKE) {
            if (panel != null) wakeFromPassthrough(showHint = true)
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "桌面陪伴", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
        } catch (_: RuntimeException) { stopSelf(); return START_NOT_STICKY }
        running = true
        if (panel == null) attach()
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(this, 1, stopIntent(this), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, openIntent(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (passthrough) "伙伴已进入穿透模式" else "伙伴正在桌面陪伴")
            .setContentText(
                if (passthrough) "点击穿透到底层应用；点「唤醒互动」或轻摇手机恢复。"
                else "轻触互动，按住一秒可移动或打开菜单。"
            )
            .setContentIntent(open)
            .setOngoing(true)
        if (passthrough) {
            val wake = PendingIntent.getService(this, 3, wakeIntent(this), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, "唤醒互动", wake).build())
        }
        builder.addAction(Notification.Action.Builder(null, "停止", stop).build())
        return builder.build()
    }

    private fun updateNotification() {
        if (!running) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification()) }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attach() {
        val view = CompanionOverlayPanel(this); panel = view
        placeRole(OverlaySettings())
        view.model.onStatus = { if (it != null) bubble("形象暂时无法显示，可关闭后重试。") }
        view.model.onInteraction = { react(CompanionTrigger.valueOf(it.name), animate = false) }
        view.model.onModelLoaded = { metrics ->
            modelMetrics = metrics
            val current = lastSettings ?: OverlaySettings()
            if (!dragging) placeRole(current)
            syncStageAndWalk(current)
        }
        view.model.contentDescription = "桌面伙伴，轻触互动，滑动抚摸，按住一秒移动或打开菜单"
        view.model.setOnLongClickListener { showMenu(); true }
        gesture = CompanionTouchGesture(view.model,
            feedback = { view.model.animate().scaleX(1.035f).scaleY(1.035f).setDuration(140).withEndAction {
                view.model.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
            }.start() },
            stroke = { x, y ->
                if (x.isNaN()) view.model.followTouch(0f, 0f)
                else {
                    view.model.followTouch(x / view.model.width.coerceAtLeast(1) * 2 - 1, 1 - y / view.model.height.coerceAtLeast(1) * 2)
                    view.model.interactAt(x, y, stroke = true)
                }
            },
            tap = { x, y -> view.model.interactAt(x, y) },
            drag = { dx, dy ->
                dragging = true
                passthroughJob?.cancel()
                val point = overlayPlacement(dragStartX + dx.toInt(), dragStartY + dy.toInt(), params.width, params.height, safeBounds(), false)
                params.x = point.x; params.y = point.y; updateRole()
            },
            finishDrag = { dragging = false; savePosition(); scheduleAutoPassthrough() },
            menu = { showMenu() },
            interaction = {
                lastInteraction = SystemClock.elapsedRealtime(); greetingJob?.cancel(); hideAuxiliary()
                scheduleAutoPassthrough()
                dragStartX = params.x; dragStartY = params.y
            },
            cancelled = { view.model.cancelInteraction() },
        )
        view.model.setOnTouchListener(gesture)
        try { wm.addView(view, params) } catch (_: Exception) { panel = null; view.release(); stopSelf(); return }
        scope.launch {
            try {
                val repo = withContext(Dispatchers.IO) { repositoryProvider.get().also { it.initialize() } }
                repository = repo
                repo.state.collect { state ->
                    val first = !initialized
                    Live2DModelCatalog.syncExternal(state.importedModels.map {
                        Live2DModelSpec(it.id, it.displayName, "本地导入模型", Live2DModelSource.Directory(it.directoryPath, it.modelJson))
                    })
                    view.model.setModel(state.profile.modelId)
                    if (!dragging && state.overlay != lastSettings) placeRole(state.overlay)
                    lastSettings = state.overlay
                    if (!state.overlay.autoPassthrough && passthrough) {
                        wakeFromPassthrough(showHint = false)
                    } else if (state.overlay.autoPassthrough && !passthrough && initialized) {
                        scheduleAutoPassthrough()
                    }
                    syncStageAndWalk(state.overlay)
                    chat?.render(state, updateDraft = draftWrite?.isActive != true && !sending)
                    val message = state.messages.lastOrNull { it.role == MessageRole.COMPANION }
                    val cue = message?.id.toString() + ":" + message?.status
                    if (cue != currentCue) {
                        currentCue = cue
                        if (!first) view.model.setCue(cue, if (state.generating) "THINKING" else message?.emotion?.name ?: "CALM")
                    }
                    if (first) {
                        initialized = true
                        view.visibility = if (unlocked()) View.VISIBLE else View.INVISIBLE
                        view.model.setActive(unlocked()); greet(CompanionTrigger.START)
                        scheduleAutoPassthrough()
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { bubble("伙伴暂时无法打开，请关闭后重试。") }
        }
        scope.launch { life.preferences.collect { pref = it; applyPalette() } }
        scope.launch { while (isActive) { delay(1_000); if (!Settings.canDrawOverlays(this@CompanionOverlayService)) { stopSelf(); break } } }
    }

    private fun scheduleAutoPassthrough() {
        passthroughJob?.cancel()
        val settings = lastSettings ?: return
        if (!initialized || !settings.autoPassthrough || passthrough || dragging || auxiliary != null || !unlocked()) return
        passthroughJob = scope.launch {
            delay(PASSTHROUGH_IDLE_MS)
            if (initialized && (lastSettings?.autoPassthrough == true) && !passthrough && !dragging && auxiliary == null && unlocked()) {
                enterPassthrough()
            }
        }
    }

    private fun enterPassthrough() {
        if (passthrough) return
        passthroughJob?.cancel()
        hideAuxiliary()
        gesture?.cancel()
        passthrough = true
        val settings = lastSettings ?: OverlaySettings()
        placeRole(settings)
        syncStageAndWalk(settings)
        registerShake()
        updateNotification()
    }

    private fun wakeFromPassthrough(showHint: Boolean) {
        if (!passthrough) {
            scheduleAutoPassthrough()
            return
        }
        if (auxiliary != null) hideAuxiliary()
        passthrough = false
        unregisterShake()
        val settings = lastSettings ?: OverlaySettings()
        placeRole(settings)
        syncStageAndWalk(settings)
        updateNotification()
        lastInteraction = SystemClock.elapsedRealtime()
        if (showHint) bubble("已唤醒互动，5 秒无操作后自动恢复穿透。")
        scheduleAutoPassthrough()
    }

    private fun syncStageAndWalk(settings: OverlaySettings) {
        val view = panel?.model ?: return
        view.setStage(fullWidth = passthrough, xFraction = settings.xFraction)
        view.setAutoWalk(settings.autoWalk && modelMetrics.hasLocomotion && !dragging && auxiliary == null)
    }

    private fun registerShake() {
        if (shakeRegistered) return
        val sm = sensorManager ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        shakeRegistered = sm.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_UI)
    }

    private fun unregisterShake() {
        if (!shakeRegistered) return
        sensorManager?.unregisterListener(shakeListener)
        shakeRegistered = false
    }

    private fun react(trigger: CompanionTrigger, animate: Boolean = true) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReaction < 180) return
        lastReaction = now; if (animate) panel?.model?.react(trigger.name)
        scheduleAutoPassthrough()
        if ((trigger != lastTouchTrigger || now - lastTouchBubble >= 3500) && repository != null) {
            lastTouchTrigger = trigger; lastTouchBubble = now; bubble(repository!!.localReaction(trigger).text)
        }
    }
    private fun greet(trigger: CompanionTrigger) {
        if (!initialized || !unlocked() || auxiliary != null || dragging ||
            (lastInteraction != 0L && SystemClock.elapsedRealtime() - lastInteraction < 60_000)) return
        if (greetingJob?.isActive == true) return
        greetingJob = scope.launch {
            try {
                val reply = repository?.greeting(trigger, System.currentTimeMillis(), LocalTime.now().hour, LocalDate.now().toString())
                if (reply != null && unlocked() && auxiliary == null && !dragging &&
                    (lastInteraction == 0L || SystemClock.elapsedRealtime() - lastInteraction >= 60_000)) {
                    panel?.model?.react("HEAD"); bubble(reply.text)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* 主动问候失败保持安静，聊天错误仍在聊天窗中显示。 */ }
        }
    }

    private fun showMenu() {
        passthroughJob?.cancel()
        val body = card()
        menuItem(body, "聊天", null) { showChat() }
        menuItem(body, "调整大小", null) { showSize() }
        menuItem(body, "立即进入穿透", null) { enterPassthrough() }
        menuItem(body, "安静一小时", null) {
            scope.launch { safeUpdate { it.copy(mutedUntil = System.currentTimeMillis() + 3_600_000) } }; hideAuxiliary()
        }
        menuItem(body, "陪伴设置", null) { showSettings() }
        menuItem(body, "关闭桌面陪伴", null) { stopAfterDraft() }
        showAuxiliary(body, dp(178), false, 8_000)
    }
    private fun showSize() {
        passthroughJob?.cancel()
        val body = card()
        val value = TextView(this).apply { textSize = 14f; setTextColor(palette.colors.ink.toArgb()) }
        body.addView(value)
        val slider = SeekBar(this).apply { max = 25; progress = (((repository?.state?.value?.overlay?.heightFraction ?: .25f) - .15f) * 100).roundToInt() }
        fun updateLabel(progress: Int) { value.text = "角色大小 · " + (progress + 15) + "%" }
        updateLabel(slider.progress)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabel(progress)
                if (fromUser) { dismissJob?.cancel(); placeRole((lastSettings ?: OverlaySettings()).copy(heightFraction = (progress + 15) / 100f)) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) { dismissJob?.cancel() }
            override fun onStopTrackingTouch(seekBar: SeekBar?) { scope.launch { safeUpdate { it.copy(heightFraction = (slider.progress + 15) / 100f) } } }
        })
        body.addView(slider); menuItem(body, "完成", null) { hideAuxiliary() }
        showAuxiliary(body, dp(232), false)
    }
    private fun showSettings() {
        passthroughJob?.cancel()
        val body = card()
        val settings = repository?.state?.value?.overlay ?: OverlaySettings()
        menuItem(body, (if (settings.autoPassthrough) "✓ " else "") + "5 秒无操作自动穿透", null) {
            scope.launch { safeUpdate { it.copy(autoPassthrough = !it.autoPassthrough) }; showSettings() }
        }
        menuItem(body, (if (settings.autoWalk) "✓ " else "") + "支持时自动横向走动", null) {
            scope.launch { safeUpdate { it.copy(autoWalk = !it.autoWalk) }; showSettings() }
        }
        GreetingMode.entries.forEach { mode ->
            menuItem(body, (if (settings.greetingMode == mode) "✓ " else "") + when (mode) {
                GreetingMode.OFF -> "关闭主动发言"; GreetingMode.LOCAL -> "本地短句"; GreetingMode.LOCAL_AI -> "本地＋AI"
            }, null) { scope.launch { safeUpdate { it.copy(greetingMode = mode) }; showSettings() } }
        }
        val quiet = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val start = NumberPicker(this).apply { minValue = 0; maxValue = 23; value = settings.quietStartHour; contentDescription = "安静开始小时"; descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS }
        val end = NumberPicker(this).apply { minValue = 0; maxValue = 23; value = settings.quietEndHour; contentDescription = "安静结束小时"; descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS }
        quiet.addView(start, LinearLayout.LayoutParams(0, dp(110), 1f))
        quiet.addView(TextView(this).apply { text = "至"; setTextColor(palette.colors.ink.toArgb()) })
        quiet.addView(end, LinearLayout.LayoutParams(0, dp(110), 1f))
        body.addView(TextView(this).apply { text = "安静时段（小时，相同表示关闭）"; textSize = 12f; setTextColor(palette.colors.muted.toArgb()) })
        body.addView(quiet)
        menuItem(body, "保存安静时段", null) {
            scope.launch { safeUpdate { it.copy(quietStartHour = start.value, quietEndHour = end.value) } }; hideAuxiliary()
        }
        menuItem(body, "打开伙伴设置", null) { hideAuxiliary(); startActivity(openIntent(settings = true)) }
        showAuxiliary(body, dp(248), false)
    }

    private fun showChat() {
        greetingJob?.cancel()
        passthroughJob?.cancel()
        val view = CompanionOverlayChat(this)
        view.palette(palette)
        repository?.state?.value?.let { view.render(it) }
        view.input.isEnabled = repository != null; view.send.isEnabled = repository != null && !sending
        view.onDraft = { text ->
            val previous = draftWrite; val version = ++draftVersion
            draftWrite = scope.launch {
                try {
                    previous?.join(); repository?.saveDraft(text)
                    if (draftVersion == version && !sending) repository?.state?.value?.let { chat?.render(it, updateBubble = false) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { chat?.failure("草稿未保存，请重试。") }
            }
        }
        view.collapse.setOnClickListener { hideAuxiliary() }
        view.open.setOnClickListener { hideAuxiliary(); startActivity(openIntent()) }
        view.send.setOnClickListener {
            val repo = repository ?: return@setOnClickListener
            if (repo.state.value.generating) { scope.launch { repo.cancel() }; return@setOnClickListener }
            val text = view.input.text.toString()
            if (text.isBlank() || sending) return@setOnClickListener
            sending = true; view.send.isEnabled = false
            scope.launch {
                try { draftWrite?.join(); repo.send(text, UUID.randomUUID().toString()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { chat?.failure("发送未完成，请重试。") }
                finally { sending = false; chat?.send?.isEnabled = true }
            }
        }
        showAuxiliary(view, dp(320), true)
    }
    private fun bubble(text: String) {
        if (!unlocked() || auxiliary != null || dragging) return
        val view = TextView(this).apply {
            this.text = text; textSize = 14f; maxLines = 3; setTextColor(palette.colors.ink.toArgb())
            setPadding(dp(13), dp(10), dp(13), dp(10)); background = rounded(18); alpha = 0f
        }
        showAuxiliary(view, dp(184), false, 5_000)
        view.animate().alpha(1f).setDuration(180).start()
    }
    private fun card() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)); background = rounded(20) }
    private fun menuItem(parent: LinearLayout, title: String, detail: String?, action: () -> Unit) {
        parent.addView(TextView(this).apply {
            text = if (detail == null) title else "$title\n$detail"; textSize = 14f; setTextColor(palette.colors.ink.toArgb())
            setPadding(dp(10), dp(10), dp(10), dp(10)); isClickable = true; isFocusable = true
            contentDescription = title; setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1, -2))
    }
    private fun rounded(radius: Int) = GradientDrawable().apply {
        setColor(palette.colors.background.toArgb()); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), palette.colors.line.toArgb())
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun showAuxiliary(view: View, width: Int, focusable: Boolean, timeout: Long = 0) {
        hideAuxiliary()
        if (panel == null || !unlocked()) return
        auxiliary = view; chat = view as? CompanionOverlayChat
        val bounds = safeBounds()
        val layout = windowParams(focusable).apply {
            this.width = minOf(width, bounds.width()); height = WindowManager.LayoutParams.WRAP_CONTENT
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        if (passthrough) {
            layout.applyCompanionOverlayTouchMode(true, maximumTouchOpacity, sharesOpacity = true)
            updateRole()
        }
        view.measure(View.MeasureSpec.makeMeasureSpec(layout.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((bounds.height() * .65f).toInt(), View.MeasureSpec.AT_MOST))
        positionAuxiliary(view, layout)
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && auxiliary === view && view !is CompanionOverlayChat) { hideAuxiliary(); true } else false
        }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (auxiliary === view && positionAuxiliary(view, layout)) runCatching { wm.updateViewLayout(view, layout) }
        }
        try {
            wm.addView(view, layout)
        } catch (_: Exception) {
            auxiliary = null; chat = null
            if (passthrough) updateRole()
            return
        }
        if (timeout > 0) dismissJob = scope.launch {
            delay(timeout)
            if (auxiliary === view) {
                view.animate().alpha(0f).setDuration(180).start(); delay(180)
                if (auxiliary === view) hideAuxiliary()
            }
        }
    }
    private fun positionAuxiliary(view: View, layout: WindowManager.LayoutParams): Boolean {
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
    private fun hideAuxiliary() {
        dismissJob?.cancel(); dismissJob = null
        val closing = auxiliary
        closing?.let { view ->
            view.animate().cancel()
            if (view is CompanionOverlayChat) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.input.windowToken, 0)
                view.input.clearFocus(); view.release()
            }
            runCatching { wm.removeViewImmediate(view) }
        }
        auxiliary = null; chat = null
        if (closing != null && passthrough) updateRole()
        lastSettings?.let { syncStageAndWalk(it) }
        scheduleAutoPassthrough()
    }
    private fun safeBounds(): Rect = if (Build.VERSION.SDK_INT >= 30) {
        val metrics = wm.currentWindowMetrics
        val inset = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        Rect(inset.left, inset.top, metrics.bounds.width() - inset.right, metrics.bounds.height() - inset.bottom)
    } else {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        Rect(0, dp(24), metrics.widthPixels, metrics.heightPixels - dp(24))
    }
    private fun placeRole(settings: OverlaySettings) {
        val bounds = safeBounds()
        roleBounds = Rect(bounds)
        val target = overlayWindowLayout(bounds, settings, modelMetrics.canvasAspect, passthrough, dp(72))
        params.width = target.width
        params.height = target.height
        params.x = target.x
        params.y = target.y
        updateRole()
    }
    private fun savePosition() {
        if (passthrough) return
        val bounds = safeBounds()
        val x = (params.x - bounds.left).toFloat() / (bounds.width() - params.width).coerceAtLeast(1)
        val y = (params.y - bounds.top).toFloat() / (bounds.height() - params.height).coerceAtLeast(1)
        scope.launch { safeUpdate { it.copy(xFraction = x, yFraction = y) } }
    }
    private suspend fun safeUpdate(transform: (OverlaySettings) -> OverlaySettings) {
        try { repository?.updateOverlay(transform) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { bubble("设置未保存，请重试。") }
    }
    private fun updateRole() {
        val view = panel?.takeIf { it.isAttachedToWindow } ?: return
        params.applyCompanionOverlayTouchMode(passthrough, maximumTouchOpacity, sharesOpacity = auxiliary != null)
        runCatching { wm.updateViewLayout(view, params) }.onFailure { stopSelf() }
    }
    private fun applyPalette() {
        pref?.let {
            val dark = when (it.theme) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
            palette = DocumentPalette.valueOf(it.resolvedDocumentTheme(dark).name)
        }
        chat?.palette(palette)
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 输入法／硬件键盘也会派发配置变更，不能因此销毁正在输入的小窗。
        if (newConfig.orientation != orientation || safeBounds() != roleBounds) {
            hideAuxiliary(); gesture?.cancel(); dragging = false
            orientation = newConfig.orientation
            placeRole(repository?.state?.value?.overlay ?: OverlaySettings())
        }
        applyPalette()
    }
    private fun unlocked() = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private fun stopAfterDraft() { scope.launch { draftWrite?.join(); stopSelf() } }
    private fun openIntent(settings: Boolean = false) = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(if (settings) "open-companion-settings" else "open-companion", true)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun windowParams(focusable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH),
        android.graphics.PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }
    override fun onDestroy() {
        running = false
        passthroughJob?.cancel(); unregisterShake()
        gesture?.cancel(); hideAuxiliary(); scope.cancel(); panel?.release()
        panel?.let { runCatching { wm.removeViewImmediate(it) } }; panel = null
        unregisterReceiver(screenReceiver); stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "companion-overlay"
        private const val NOTIFICATION_ID = 1024
        private const val STOP = "companion.stop"
        private const val WAKE = "companion.wake"
        private const val PASSTHROUGH_IDLE_MS = 5_000L
        private const val SHAKE_G_THRESHOLD = 2.15f
        @Volatile internal var running = false
        internal fun stopIntent(context: Context): Intent = Intent(context, CompanionOverlayService::class.java).setAction(STOP)
        internal fun wakeIntent(context: Context): Intent = Intent(context, CompanionOverlayService::class.java).setAction(WAKE)
    }
}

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
