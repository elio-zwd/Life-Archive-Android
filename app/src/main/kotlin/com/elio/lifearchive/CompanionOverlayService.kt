package com.elio.lifearchive

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.inputmethod.InputMethodManager
import com.elio.lifearchive.core.designsystem.DocumentPalette
import com.elio.lifearchive.core.live2d.Live2DModelCatalog
import com.elio.lifearchive.core.live2d.Live2DModelMetrics
import com.elio.lifearchive.core.live2d.Live2DModelSource
import com.elio.lifearchive.core.live2d.Live2DModelSpec
import com.elio.lifearchive.core.preferences.*
import com.elio.lifearchive.domain.pet.*
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlin.math.sqrt

/** 服务只管理系统窗口；聊天和主动问候分别通过伙伴公开接口提交。 */
@AndroidEntryPoint
class CompanionOverlayService : Service() {
    @Inject lateinit var repositoryProvider: Provider<CompanionRepository>
    @Inject lateinit var preferences: PreferencesRepository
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
    private val chatActions = CompanionChatActions(scope, { repository }, { chat })
    private val windows by lazy { CompanionWindowLayout(params, wm, ::dp) }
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
    private var currentCue = ""
    private var orientation = Configuration.ORIENTATION_UNDEFINED
    private var roleBounds = Rect()
    private val params = companionWindowParams(false)
    private val maximumTouchOpacity by lazy { maximumOverlayTouchOpacity() }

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
        view.model.onTap = { react(CompanionTrigger.BODY) }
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
                    react(CompanionTrigger.STROKE)
                }
            },
            tap = { y -> react(if (y < view.model.height * .36f) CompanionTrigger.HEAD else CompanionTrigger.BODY) },
            drag = { dx, dy ->
                dragging = true
                passthroughJob?.cancel()
                val point = overlayPlacement(dragStartX + dx.toInt(), dragStartY + dy.toInt(), params.width, params.height, windows.safeBounds(), false)
                params.x = point.x; params.y = point.y; updateRole()
            },
            finishDrag = { dragging = false; savePosition(); scheduleAutoPassthrough() },
            menu = { showMenu() },
            interaction = {
                lastInteraction = SystemClock.elapsedRealtime(); greetingJob?.cancel(); hideAuxiliary()
                scheduleAutoPassthrough()
                dragStartX = params.x; dragStartY = params.y
            },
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
                    chat?.render(state, updateDraft = chatActions.canRefreshDraft)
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
        scope.launch { preferences.preferences.collect { pref = it; applyPalette() } }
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

    private fun react(trigger: CompanionTrigger) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReaction < 180) return
        lastReaction = now; panel?.model?.react(trigger.name)
        scheduleAutoPassthrough()
        if (now - lastTouchBubble >= 12_000 && repository != null) {
            lastTouchBubble = now; bubble(repository!!.localReaction(trigger).text)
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
        val body = CompanionOverlayMenus(this, palette).menu(
            ::showChat, ::showSize, ::enterPassthrough,
            mute = {
                scope.launch { safeUpdate { it.copy(mutedUntil = System.currentTimeMillis() + 3_600_000) } }
                hideAuxiliary()
            },
            settings = ::showSettings, stop = ::stopAfterDraft,
        )
        showAuxiliary(body, dp(178), false, 8_000)
    }

    private fun showSize() {
        passthroughJob?.cancel()
        val body = CompanionOverlayMenus(this, palette).size(
            heightFraction = repository?.state?.value?.overlay?.heightFraction ?: .25f,
            onTouch = { dismissJob?.cancel() },
            onPreview = { placeRole((lastSettings ?: OverlaySettings()).copy(heightFraction = it)) },
            onSave = { slider -> scope.launch { safeUpdate { it.copy(heightFraction = (slider.progress + 15) / 100f) } } },
            onDone = ::hideAuxiliary,
        )
        showAuxiliary(body, dp(232), false)
    }

    private fun showSettings() {
        passthroughJob?.cancel()
        val body = CompanionOverlayMenus(this, palette).settings(
            settings = repository?.state?.value?.overlay ?: OverlaySettings(),
            onChange = { transform -> scope.launch { safeUpdate(transform); showSettings() } },
            onSaveQuietHours = { start, end ->
                scope.launch { safeUpdate { it.copy(quietStartHour = start.value, quietEndHour = end.value) } }
                hideAuxiliary()
            },
            onOpen = { hideAuxiliary(); startActivity(openIntent(settings = true)) },
        )
        showAuxiliary(body, dp(248), false)
    }

    private fun showChat() {
        greetingJob?.cancel()
        passthroughJob?.cancel()
        val view = CompanionOverlayChat(this)
        view.palette(palette)
        repository?.state?.value?.let { view.render(it) }
        chatActions.bind(view, ::hideAuxiliary) { startActivity(openIntent()) }
        showAuxiliary(view, dp(320), true)
    }
    private fun bubble(text: String) {
        if (!unlocked() || auxiliary != null || dragging) return
        val view = CompanionOverlayMenus(this, palette).bubble(text)
        showAuxiliary(view, dp(184), false, 5_000)
        view.animate().alpha(1f).setDuration(180).start()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun showAuxiliary(view: View, width: Int, focusable: Boolean, timeout: Long = 0) {
        hideAuxiliary()
        if (panel == null || !unlocked()) return
        auxiliary = view; chat = view as? CompanionOverlayChat
        val bounds = windows.safeBounds()
        val layout = companionWindowParams(focusable).apply {
            this.width = minOf(width, bounds.width()); height = WindowManager.LayoutParams.WRAP_CONTENT
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        if (passthrough) {
            layout.applyCompanionOverlayTouchMode(true, maximumTouchOpacity, sharesOpacity = true)
            updateRole()
        }
        view.measure(View.MeasureSpec.makeMeasureSpec(layout.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((bounds.height() * .65f).toInt(), View.MeasureSpec.AT_MOST))
        windows.positionAuxiliary(view, layout)
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && auxiliary === view && view !is CompanionOverlayChat) { hideAuxiliary(); true } else false
        }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (auxiliary === view && windows.positionAuxiliary(view, layout)) runCatching { wm.updateViewLayout(view, layout) }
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
    private fun placeRole(settings: OverlaySettings) {
        val bounds = windows.safeBounds()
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
        val bounds = windows.safeBounds()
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
        if (newConfig.orientation != orientation || windows.safeBounds() != roleBounds) {
            hideAuxiliary(); gesture?.cancel(); dragging = false
            orientation = newConfig.orientation
            placeRole(repository?.state?.value?.overlay ?: OverlaySettings())
        }
        applyPalette()
    }
    private fun unlocked() = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private fun stopAfterDraft() { scope.launch { chatActions.awaitDraft(); stopSelf() } }
    private fun openIntent(settings: Boolean = false) = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(if (settings) "open-companion-settings" else "open-companion", true)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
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
