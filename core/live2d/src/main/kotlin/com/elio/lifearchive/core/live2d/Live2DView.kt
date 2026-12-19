package com.elio.lifearchive.core.live2d

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.TextureView
import android.view.ViewConfiguration
import android.os.SystemClock
import kotlin.math.hypot

enum class Live2DInteraction { HEAD, BODY, STROKE }

/** 原生透明 TextureView；宿主明确设置 active 与 model，避免页面存活就持续渲染。 */
class Live2DView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    var onStatus: (String?) -> Unit = {}
    var onTap: () -> Unit = {}
    var onInteraction: (Live2DInteraction) -> Unit = {}
    var onModelLoaded: (Live2DModelMetrics) -> Unit = {}
    var allowParentScroll: Boolean = false
    private var renderThread: CubismRenderThread? = null
    private var lease: Any? = null
    private var active = false
    private var mood = "CALM"
    private var token = "initial"
    private var modelSpec: Live2DModelSpec = Live2DModelCatalog.resolve(null)
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var cancelled = false
    private var interactionGeneration = 0L
    private var lastStroke = Long.MIN_VALUE
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var compactFraming = false
    private var fullWidthStage = false
    private var stageX = 0.85f
    private var autoWalk = false
    init {
        isOpaque = false
        surfaceTextureListener = this
        isClickable = true
        contentDescription = "伙伴形象，轻触互动"
    }
    val currentModelSpec: Live2DModelSpec get() = modelSpec
    fun setModel(modelId: String?) = setModel(Live2DModelCatalog.resolve(modelId))
    fun setModel(spec: Live2DModelSpec) {
        if (modelSpec == spec) return
        interactionGeneration++
        cancelled = true
        modelSpec = spec
        lease?.let { renderThread?.model(it, spec) }
    }
    fun setActive(value: Boolean) { if (active && !value) cancelInteraction(); active = value; updateVisibility() }
    fun setCompactFraming(enabled: Boolean) { compactFraming = enabled; lease?.let { renderThread?.framing(it, enabled) } }
    fun setStage(fullWidth: Boolean, xFraction: Float) {
        fullWidthStage = fullWidth
        stageX = xFraction.coerceIn(0f, 1f)
        lease?.let { renderThread?.stage(it, fullWidthStage, stageX) }
    }
    fun setAutoWalk(enabled: Boolean) {
        autoWalk = enabled
        lease?.let { renderThread?.autoWalk(it, enabled) }
    }
    /** 系统角色窗口自行识别手势；不改变页面原有的触摸路径。 */
    fun followTouch(x: Float, y: Float) { lease?.let { renderThread?.touch(it, x.coerceIn(-1f, 1f), y.coerceIn(-1f, 1f), false) } }
    fun react(kind: String) { if (kind in setOf("HEAD", "BODY", "STROKE")) lease?.let { renderThread?.react(it, kind) } }
    /** 输入窗口像素坐标，命中和动作在 GL 线程以实际模型变换统一判定。 */
    fun interactAt(x: Float, y: Float, stroke: Boolean = false) {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f || x > width || y > height) return
        val now = SystemClock.elapsedRealtime()
        if (stroke && lastStroke != Long.MIN_VALUE && now - lastStroke < 180) return
        if (stroke) lastStroke = now
        val id = lease ?: return
        val spec = modelSpec
        val generation = interactionGeneration
        renderThread?.interact(id, spec, x / width.coerceAtLeast(1) * 2 - 1, 1 - y / height.coerceAtLeast(1) * 2, stroke) { kind ->
            post {
                if (lease === id && modelSpec == spec && interactionGeneration == generation && active && isShown) {
                    onInteraction(Live2DInteraction.valueOf(kind))
                    if (!stroke) onTap()
                }
            }
        }
    }
    /** 取消的手势或移除窗口不得迟到地显示触摸气泡。 */
    fun cancelInteraction() { interactionGeneration++; followTouch(0f, 0f) }
    fun setCue(token: String, mood: String) {
        this.token = token
        this.mood = mood.takeIf { it in setOf("CALM", "HAPPY", "THINKING", "CARING") } ?: "CALM"
        lease?.let { renderThread?.cue(it, this.token, this.mood) }
    }
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val id = Any()
        lease = id
        renderThread = Pool.acquire().also { engine ->
            engine.attach(id, surface, context.applicationContext.assets, width, height, modelSpec,
                error = { post { if (lease === id) onStatus("形象暂时无法显示，可切换页面重试；对话和记忆仍可使用。") } },
                ready = { spec, metrics -> post { if (lease === id && modelSpec == spec) { onStatus(null); onModelLoaded(metrics) } } })
            engine.cue(id, token, mood)
            engine.framing(id, compactFraming)
            engine.stage(id, fullWidthStage, stageX)
            engine.autoWalk(id, autoWalk)
        }
        updateVisibility()
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        lease?.let { renderThread?.resize(it, width, height) }
    }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val id = lease
        val engine = renderThread
        lease = null; renderThread = null
        interactionGeneration++
        if (id != null && engine != null) engine.detach(id, surface)
        else surface.release()
        return false
    }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); updateVisibility() }
    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); updateVisibility() }
    private fun updateVisibility() {
        lease?.let { renderThread?.visible(it, active && isShown && windowVisibility == VISIBLE) }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                interactionGeneration++; downX = event.x; downY = event.y; moved = false; cancelled = false
                if (!allowParentScroll) parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (hypot(event.x - downX, event.y - downY) > touchSlop) moved = true
                if (!cancelled) {
                    followTouch(event.x / width.coerceAtLeast(1) * 2 - 1, 1 - event.y / height.coerceAtLeast(1) * 2)
                    if (moved) interactAt(event.x, event.y, stroke = true)
                }
            }
            MotionEvent.ACTION_UP -> {
                followTouch(0f, 0f)
                if (!cancelled && !moved && hypot(event.x - downX, event.y - downY) <= touchSlop) {
                    super.performClick()
                    interactAt(event.x, event.y)
                }
                cancelled = true
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                cancelled = true; cancelInteraction(); parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
    override fun performClick(): Boolean {
        super.performClick()
        react("BODY")
        onInteraction(Live2DInteraction.BODY)
        onTap()
        return true
    }
    // 保留一个空闲线程序列化重新打开；零窗口时没有 EGL、模型、纹理或帧循环。
    private object Pool {
        private var engine: CubismRenderThread? = null
        fun acquire(): CubismRenderThread = engine ?: CubismRenderThread().also { engine = it }
    }
}
