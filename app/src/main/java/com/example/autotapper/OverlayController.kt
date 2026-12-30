package com.example.autotapper

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 悬浮窗控制面板 + 全屏取点层。
 *
 * 面板刻意不放 EditText：无障碍服务的窗口没法弹输入法，
 * 用 +/- 步进调间隔反而更快（单击 ±10ms，按住不放连续加减）。
 */
class OverlayController(private val service: TapService) {

    private val ctx: Context = service.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = ctx.getSharedPreferences(TapService.PREFS, Context.MODE_PRIVATE)

    // 连点节拍跑在独立 HandlerThread 上，刷新 UI 必须切回主线程
    private val main = Handler(Looper.getMainLooper())

    private var panel: View? = null
    private var lp: WindowManager.LayoutParams? = null

    private var capView: View? = null
    private var capLp: WindowManager.LayoutParams? = null

    private var tvInterval: TextView? = null
    private var tvHold: TextView? = null
    private var tvPoints: TextView? = null
    private var tvToggle: TextView? = null

    /** 面板上的按住连发器，hide 时要一起清掉，否则松手事件丢了会一直跑 */
    private val repeaters = mutableListOf<Runnable>()

    private var downRawX = 0f
    private var downRawY = 0f
    private var originX = 0
    private var originY = 0

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE

    // ---------------- 面板 ----------------

    fun show() {
        if (panel != null) return
        val v = LayoutInflater.from(ctx).inflate(R.layout.overlay_panel, null)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 上次拖到哪，下次还在哪
            x = prefs.getInt("panelX", 24)
            y = prefs.getInt("panelY", 160)
        }

        tvInterval = v.findViewById(R.id.tv_interval)
        tvHold = v.findViewById(R.id.tv_hold)
        tvPoints = v.findViewById(R.id.tv_points)
        tvToggle = v.findViewById(R.id.tv_toggle)

        // 间隔步进：单击一次；按住不放 → 0.4 秒后开始连续，每 50ms 跳一次
        bindRepeat(v.findViewById(R.id.tv_int_down)) { nudgeInterval(-1) }
        bindRepeat(v.findViewById(R.id.tv_int_up)) { nudgeInterval(1) }

        // 按住时长步进
        bindRepeat(v.findViewById(R.id.tv_hold_down)) { service.setHold(service.holdMs - 5) }
        bindRepeat(v.findViewById(R.id.tv_hold_up)) { service.setHold(service.holdMs + 5) }

        // 方案 1~4：点一下立即切换
        val presetIds = intArrayOf(R.id.tv_p1, R.id.tv_p2, R.id.tv_p3, R.id.tv_p4)
        presetIds.forEachIndexed { i, id ->
            v.findViewById<View>(id).setOnClickListener { service.applyPreset(i) }
        }

        v.findViewById<View>(R.id.tv_pick).setOnClickListener { service.pickPoints() }
        v.findViewById<View>(R.id.tv_clear).setOnClickListener { service.updatePoints(emptyList()) }
        v.findViewById<View>(R.id.tv_toggle).setOnClickListener { service.toggle() }
        v.findViewById<View>(R.id.tv_close).setOnClickListener { hide() }

        // 拖动
        val drag = v.findViewById<View>(R.id.tv_drag)
        drag.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX
                    downRawY = e.rawY
                    originX = p.x
                    originY = p.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = originX + (e.rawX - downRawX).toInt()
                    p.y = originY + (e.rawY - downRawY).toInt()
                    try {
                        wm.updateViewLayout(v, p)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putInt("panelX", p.x).putInt("panelY", p.y).apply()
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(v, p)
            panel = v
            lp = p
        } catch (e: Exception) {
            e.printStackTrace()
        }
        refresh()
    }

    fun hide() {
        // 取点层若还挂着，会一直挡屏幕，一并清掉
        endCapture()
        repeaters.forEach { main.removeCallbacks(it) }
        repeaters.clear()
        panel?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        panel = null
        lp = null
    }

    /** 面板当前是否挂在窗口上（区别于「悬浮窗权限是否已授」） */
    fun isPanelVisible(): Boolean = panel != null

    fun refresh() {
        main.post {
            tvInterval?.text = service.intervalMs.toString()
            tvHold?.text = service.holdMs.toString()
            val n = service.points.size
            val base = when (n) {
                0 -> "未设置坐标"
                1 -> "点(${service.points[0].x},${service.points[0].y})"
                else -> "坐标点 $n 个（轮流）"
            }
            // ✓ 成功 / ✗ 失败：失败数一直涨说明系统在丢手势，间隔该调大了
            val extra = buildString {
                if (service.jitterMs > 0) append("抖动${service.jitterMs}ms ")
                if (service.posJitter > 0) append("偏移${service.posJitter}px ")
                if (service.maxClicks > 0) append("${service.okCount}/${service.maxClicks}")
            }.trim()
            tvPoints?.text = buildString {
                append(base)
                append("\n✓ ${service.okCount}   ✗ ${service.failCount}")
                if (extra.isNotEmpty()) {
                    append("\n")
                    append(extra)
                }
            }
            tvToggle?.apply {
                if (service.running) {
                    text = "■  停止"
                    setBackgroundColor(0xFFB3372B.toInt())
                } else {
                    text = "▶  开始"
                    setBackgroundColor(0xFF1F6F4A.toInt())
                }
            }
        }
    }

    /**
     * 按住连发：按下立即触发一次；继续按住超过 initialDelay 后，每 period 触发一次；
     * 松手或滑出立刻停止。
     *
     * 用 OnTouchListener 而不是 OnLongClickListener —— 长按监听只在 500ms 时回一次，
     * 做不出"连续加减"。另外一旦设了 OnTouchListener，OnClickListener 不会再触发，
     * 所以单击那一次也要在这里做（ACTION_DOWN 时立即 step()）。
     */
    private fun bindRepeat(
        view: View,
        initialDelay: Long = 400L,
        period: Long = 50L,
        step: () -> Unit
    ) {
        var pressed = false
        var startAt = 0L
        val repeater = object : Runnable {
            override fun run() {
                if (!pressed) return
                // 安全阀：万一手势事件丢了（滑出窗口/系统取消），最多连发 15 秒自动停
                if (SystemClock.uptimeMillis() - startAt > 15_000L) {
                    pressed = false
                    return
                }
                step()
                main.postDelayed(this, period)
            }
        }
        repeaters.add(repeater)
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = true
                    startAt = SystemClock.uptimeMillis()
                    step()
                    main.postDelayed(repeater, initialDelay)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pressed = false
                    main.removeCallbacks(repeater)
                }
            }
            true
        }
    }

    /**
     * 间隔步进用自适应步长，否则从 100ms 调到 10000ms 要按几百次。
     * < 500ms 步长 10；500~1999 步长 50；≥ 2000 步长 200。
     */
    private fun nudgeInterval(dir: Int) {
        val cur = service.intervalMs
        val step = when {
            cur >= 2000L -> 200L
            cur >= 500L -> 50L
            else -> 10L
        }
        service.setInterval(cur + dir * step)
    }

    // ---------------- 全屏取点 ----------------

    /**
     * 铺一层全屏透明窗口，点哪记哪（可连续点，追加多个坐标），
     * 右上角【结束】收工。
     *
     * 关键：横屏游戏里取点才有意义，坐标系是当前旋转后的屏幕坐标，
     * 竖屏下取的点进游戏会错位。所以取点要在游戏正在跑的时候做。
     */
    fun startCapture(onDone: (List<Pt>) -> Unit) {
        if (capView != null) return

        val root = FrameLayout(ctx)
        root.setBackgroundColor(0x22000000)

        val hint = TextView(ctx).apply {
            text = "点击要连点的位置\n可连续点多个坐标，右上角【结束】收工"
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(0xEE0E141A.toInt())
            setPadding(40, 28, 40, 28)
            gravity = Gravity.CENTER
        }
        root.addView(
            hint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        )

        val done = TextView(ctx).apply {
            text = "结束"
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(0xFF1F6F4A.toInt())
            setPadding(44, 22, 44, 22)
            isClickable = true
        }
        root.addView(
            done,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = 120
                rightMargin = 28
            }
        )

        val collected = mutableListOf<Pt>()

        done.setOnClickListener {
            endCapture()
            onDone(collected.toList())
        }

        root.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val x = e.rawX.toInt()
                val y = e.rawY.toInt()
                collected.add(Pt(x, y))
                hint.text = "已记录 ${collected.size} 个坐标\n最后一次 ($x, $y)\n右上角【结束】"
            }
            true
        }

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        try {
            wm.addView(root, p)
            capView = root
            capLp = p
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun endCapture() {
        capView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        capView = null
        capLp = null
    }
}
