package com.example.autotapper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import kotlin.random.Random

/** 一个屏幕坐标点 */
data class Pt(val x: Int, val y: Int)

/**
 * 连点核心 · v3
 *
 * 三条铁律，缺一条就会"跑一段时间后停不下来"：
 *
 * 1) 状态单线程：tick / inFlight / runId / nextTick 全部只在一个 HandlerThread 上读写。
 *    v2 里 finishGesture 是从手势回调线程直接调的，跟 tick 线程并发 post，
 *    交错时会排进两条 tick 链 → 点击频率翻倍，且 stop() 清不干净。
 *
 * 2) 世代号 runId：每次 start/stop 都 ++。手势回调回来时先比对世代号，
 *    不是当前这一代就丢弃 —— 防止"停止后又开始"时旧回调把链续上。
 *
 * 3) 同时只有一个手势在飞：等 GestureResultCallback 才排下一次；失败退避。
 */
class TapService : AccessibilityService() {

    companion object {
        const val PREFS = "tapper"
        const val K_INTERVAL = "interval"
        const val K_HOLD = "hold"
        const val K_POINTS = "points"
        const val K_JITTER = "jitter"
        const val K_POS_JITTER = "posJitter"
        const val K_MAX_CLICKS = "maxClicks"
        const val K_DELAY = "delay"
        const val K_VOLUME_KEY = "volumeKey"

        const val RETRY_BACKOFF_MS = 150L
        const val CALLBACK_TIMEOUT_MS = 1200L

        @Volatile
        var instance: TapService? = null
            private set

        /** 解析 "540,1200;600,1300" 形式的坐标串，非法段直接丢掉 */
        fun parsePoints(s: String?): MutableList<Pt> {
            val out = mutableListOf<Pt>()
            if (s.isNullOrBlank()) return out
            for (seg in s.split(';', '；', '\n')) {
                val t = seg.trim()
                if (t.isEmpty()) continue
                val parts = t.split(',', '，', ' ', ':')
                if (parts.size < 2) continue
                val x = parts[0].trim().toIntOrNull() ?: continue
                val y = parts[1].trim().toIntOrNull() ?: continue
                if (x < 0 || y < 0) continue
                out.add(Pt(x, y))
            }
            return out
        }

        fun pointsToString(list: List<Pt>): String =
            list.joinToString(";") { "${it.x},${it.y}" }
    }

    var overlay: OverlayController? = null
        private set

    /** 参数 volatile：主线程 / 悬浮窗 / tick 线程跨线程读写 */
    @Volatile
    var points: MutableList<Pt> = mutableListOf(Pt(540, 1200))

    @Volatile
    var intervalMs: Long = 120L

    @Volatile
    var holdMs: Long = 40L

    /** 间隔随机抖动上限（毫秒）：实际间隔 = interval + random(0..jitter)。0 = 关闭 */
    @Volatile
    var jitterMs: Long = 0L

    /** 坐标随机偏移半径（像素）：每次点击在 ±r 范围内随机。0 = 关闭 */
    @Volatile
    var posJitter: Int = 0

    /** 点击次数上限；0 = 不限，点满自动停止 */
    @Volatile
    var maxClicks: Int = 0

    /** 启动延迟（毫秒） */
    @Volatile
    var startDelayMs: Long = 0L

    /** 音量下键启停连点（无障碍按键过滤） */
    @Volatile
    var volumeKeyToggle: Boolean = true

    /** 对外只读；真正的写入只在 doStart/doStop 里（tick 线程） */
    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var okCount: Int = 0
        private set

    @Volatile
    var failCount: Int = 0
        private set

    // tick 线程：唯一能改 tick/inFlight/runId/nextTick 的地方
    private val handlerThread = HandlerThread("tapper-tick").apply { start() }
    private val handler = Handler(handlerThread.looper)

    private var nextTick = 0L
    private var idx = 0
    private var inFlight = false
    private var inflightSince = 0L

    /** 世代号：每次 start/stop 递增，旧回调凭这个自动作废 */
    private var runId = 0L

    /** 回调丢失兜底 */
    private val watchdog = Runnable {
        if (!running) return@Runnable
        val limit = holdMs.coerceIn(1L, 400L) + CALLBACK_TIMEOUT_MS
        if (inFlight && SystemClock.uptimeMillis() - inflightSince > limit) {
            inFlight = false
            failCount++
            finishGesture(false)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        loadPrefs()
        if (overlay == null) {
            overlay = OverlayController(this).also { it.show() }
        } else {
            overlay?.show()
            overlay?.refresh()
        }
    }

    /**
     * 重新显示悬浮面板。
     * 面板点过「关闭面板」后 panel 被移除、但服务还活着，必须由外部再叫一次 show() 才能回来。
     * 主界面按钮 / onResume 都会走这里。
     */
    fun showOverlay() {
        val ov = overlay
        if (ov == null) {
            overlay = OverlayController(this).also { it.show() }
        } else {
            ov.show()
        }
    }

    fun isOverlayVisible(): Boolean = overlay?.isPanelVisible() == true

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        release()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        release()
        handlerThread.quitSafely()
        super.onDestroy()
    }

    private fun release() {
        // 这里不走 handler.post —— onDestroy 之后线程可能已经 quit。
        // 直接改 volatile + 精确移除队列，足够。
        running = false
        inFlight = false
        handler.removeCallbacks(tickRunnable)
        handler.removeCallbacks(watchdog)
        overlay?.hide()
        overlay = null
        if (instance === this) instance = null
    }

    // ---------------- 启停（全部投递到 tick 线程串行执行） ----------------

    fun start() {
        handler.post { doStart() }
    }

    fun stop() {
        handler.post { doStop() }
    }

    fun toggle() {
        handler.post {
            if (running) doStop() else doStart()
        }
    }

    private fun doStart() {
        if (running) return
        if (points.isEmpty()) {
            toast("还没有坐标点，先点【取点】")
            return
        }
        runId++                       // 旧世代的回调从这一刻起全部作废
        running = true
        idx = 0
        nextTick = 0L
        inFlight = false
        okCount = 0
        failCount = 0
        cancelPending()               // 清掉上一代残留的 tick / watchdog
        handler.postDelayed(tickRunnable, startDelayMs.coerceIn(0L, 60000L))
        overlay?.refresh()
    }

    private fun doStop() {
        if (!running) return
        runId++                       // 让还在路上的手势回调失效
        running = false
        inFlight = false
        cancelPending()
        overlay?.refresh()
    }

    private fun cancelPending() {
        handler.removeCallbacks(tickRunnable)
        handler.removeCallbacks(watchdog)
    }

    // ---------------- 点击节拍（串行） ----------------

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            if (inFlight) {
                handler.postDelayed(this, 4)
                return
            }

            val list = points
            if (list.isEmpty()) {
                doStop()
                return
            }

            if (maxClicks > 0 && okCount >= maxClicks) {
                doStop()
                toast("已点满 $maxClicks 次，自动停止")
                return
            }

            val hold = holdMs.coerceIn(1L, 400L)
            val p = list[idx % list.size]
            idx++

            val now = SystemClock.uptimeMillis()
            if (nextTick == 0L) nextTick = now

            inFlight = true
            inflightSince = now
            handler.postDelayed(watchdog, hold + CALLBACK_TIMEOUT_MS)

            fireTap(p, hold)
        }
    }

    private fun fireTap(p: Pt, hold: Long) {
        val myRun = runId

        // 位置抖动：同一个坐标机械重复点击容易被识别，且手感死板
        val r = posJitter.coerceIn(0, 100)
        val tx = if (r > 0) (p.x + Random.nextInt(-r, r + 1)).coerceAtLeast(0) else p.x
        val ty = if (r > 0) (p.y + Random.nextInt(-r, r + 1)).coerceAtLeast(0) else p.y

        val path = Path().apply { moveTo(tx.toFloat(), ty.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, hold)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                // 回调线程 != tick 线程，必须 post 回 tick 线程再改状态
                handler.post {
                    if (myRun != runId || !running) return@post
                    okCount++
                    finishGesture(true)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                handler.post {
                    if (myRun != runId || !running) return@post
                    failCount++
                    finishGesture(false)
                }
            }
        }

        val dispatched = try {
            dispatchGesture(gesture, callback, null)
        } catch (e: Exception) {
            false
        }

        // 已经在 tick 线程上了，直接收尾
        if (!dispatched) {
            failCount++
            finishGesture(false)
        }
    }

    /** 只在 tick 线程调用 */
    private fun finishGesture(ok: Boolean) {
        inFlight = false
        handler.removeCallbacks(watchdog)
        if (!running) return

        val hold = holdMs.coerceIn(1L, 400L)
        val gap = intervalMs.coerceAtLeast(hold + 10L)

        if (ok) {
            // 间隔抖动：只往后加随机量，保证不会比设定值更快
            val j = jitterMs.coerceIn(0L, 2000L)
            val extra = if (j > 0) Random.nextLong(0L, j + 1L) else 0L
            nextTick += gap + extra
        } else {
            nextTick = SystemClock.uptimeMillis() + maxOf(gap, RETRY_BACKOFF_MS)
        }

        var delay = nextTick - SystemClock.uptimeMillis()
        if (delay < 0) {
            nextTick = SystemClock.uptimeMillis()
            delay = 0
        }
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, delay)
        overlay?.refresh()
    }

    // ---------------- 参数 ----------------

    fun setInterval(ms: Long) {
        intervalMs = ms.coerceIn(PresetStore.MIN_INTERVAL, PresetStore.MAX_INTERVAL)
        savePrefs()
        overlay?.refresh()
    }

    fun setHold(ms: Long) {
        holdMs = ms.coerceIn(1L, 400L)
        savePrefs()
        overlay?.refresh()
    }

    /** 应用第 index 个方案（0-based）：同时改间隔和按住时长 */
    fun applyPreset(index: Int) {
        val list = PresetStore.load(this)
        val p = list.getOrNull(index) ?: return
        handler.post {
            intervalMs = p.intervalMs
            holdMs = p.holdMs
            savePrefs()
            overlay?.refresh()
        }
        toast("方案 ${index + 1}：间隔 ${p.intervalMs}ms / 按住 ${p.holdMs}ms")
    }

    // 不能叫 setPoints：属性 points 的 JVM setter 就叫 setPoints(List)，
    // 同名同签名会触发 Platform declaration clash。
    fun updatePoints(list: List<Pt>) {
        points = list.toMutableList()
        savePrefs()
        overlay?.refresh()
    }

    fun pickPoints() {
        val ov = overlay
        if (ov == null) {
            toast("悬浮窗还没起来，先授予悬浮窗权限")
            return
        }
        ov.startCapture { pts -> updatePoints(pts) }
    }

    fun reloadFromPrefs() {
        loadPrefs()
        overlay?.refresh()
    }

    private fun loadPrefs() {
        val sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        intervalMs = sp.getLong(K_INTERVAL, 120L)
            .coerceIn(PresetStore.MIN_INTERVAL, PresetStore.MAX_INTERVAL)
        holdMs = sp.getLong(K_HOLD, 40L).coerceIn(1L, 400L)
        jitterMs = sp.getLong(K_JITTER, 0L).coerceIn(0L, 2000L)
        posJitter = sp.getInt(K_POS_JITTER, 0).coerceIn(0, 100)
        maxClicks = sp.getInt(K_MAX_CLICKS, 0).coerceIn(0, 999999)
        startDelayMs = sp.getLong(K_DELAY, 0L).coerceIn(0L, 60000L)
        volumeKeyToggle = sp.getBoolean(K_VOLUME_KEY, true)
        val list = parsePoints(sp.getString(K_POINTS, "540,1200"))
        points = if (list.isEmpty()) mutableListOf(Pt(540, 1200)) else list
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(K_INTERVAL, intervalMs)
            .putLong(K_HOLD, holdMs)
            .putString(K_POINTS, pointsToString(points))
            .putLong(K_JITTER, jitterMs)
            .putInt(K_POS_JITTER, posJitter)
            .putInt(K_MAX_CLICKS, maxClicks)
            .putLong(K_DELAY, startDelayMs)
            .putBoolean(K_VOLUME_KEY, volumeKeyToggle)
            .apply()
    }

    // ---------------- 音量键启停 ----------------

    /**
     * 需要 accessibility_service_config.xml 里声明
     * canRequestFilterKeyEvents=true 且 flagRequestFilterKeyEvents。
     * 只吃「音量下键」，长按产生的重复按下事件忽略，只在抬起时切换一次。
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (volumeKeyToggle && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_UP) toggle()
            return true
        }
        return super.onKeyEvent(event)
    }

    private fun toast(s: String) {
        Handler(mainLooper).post {
            Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()
        }
    }
}
