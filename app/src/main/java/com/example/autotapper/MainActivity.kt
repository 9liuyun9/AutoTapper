package com.example.autotapper

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var etInterval: EditText
    private lateinit var etHold: EditText
    private lateinit var etPoints: EditText
    private lateinit var etJitter: EditText
    private lateinit var etPosJitter: EditText
    private lateinit var etMaxClicks: EditText
    private lateinit var etDelay: EditText
    private lateinit var cbVolumeKey: CheckBox
    private lateinit var tvState: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvPresetSlot: TextView
    private lateinit var tvPresetInfo: TextView

    private var presets: MutableList<Preset> = mutableListOf()
    private var presetSlot: Int = 0

    private val prefs by lazy { getSharedPreferences(TapService.PREFS, MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etInterval = findViewById(R.id.et_interval)
        etHold = findViewById(R.id.et_hold)
        etPoints = findViewById(R.id.et_points)
        etJitter = findViewById(R.id.et_jitter)
        etPosJitter = findViewById(R.id.et_pos_jitter)
        etMaxClicks = findViewById(R.id.et_max_clicks)
        etDelay = findViewById(R.id.et_delay)
        cbVolumeKey = findViewById(R.id.cb_volume_key)
        tvState = findViewById(R.id.tv_state)
        tvLog = findViewById(R.id.tv_log)
        tvPresetSlot = findViewById(R.id.tv_preset_slot)
        tvPresetInfo = findViewById(R.id.tv_preset_info)

        presets = PresetStore.load(this)
        // 每次进入 App 默认回到方案 1
        presetSlot = 0
        tvPresetSlot.setOnClickListener {
            presetSlot = (presetSlot + 1) % PresetStore.COUNT
            prefs.edit().putInt("presetSlot", presetSlot).apply()
            updatePresetUi()
        }
        findViewById<Button>(R.id.btn_preset_load).setOnClickListener { loadPreset() }
        findViewById<Button>(R.id.btn_preset_save).setOnClickListener { savePreset() }
        updatePresetUi()

        loadFromPrefs()
        // 新进入 App：默认把方案 1 的间隔/按住应用到输入框并生效
        if (savedInstanceState == null) {
            val p1 = presets.getOrNull(0)
            if (p1 != null) {
                etInterval.setText(p1.intervalMs.toString())
                etHold.setText(p1.holdMs.toString())
                save()
            }
        }

        findViewById<Button>(R.id.btn_acc).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "打开无障碍设置失败: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btn_overlay).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    Toast.makeText(this, "请到设置里手动允许「显示在其他应用上层」", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, "悬浮窗权限已授予", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btn_save).setOnClickListener {
            if (save()) toast("参数已保存")
        }

        findViewById<Button>(R.id.btn_pick).setOnClickListener {
            if (!save()) return@setOnClickListener
            val svc = TapService.instance
            if (svc == null) {
                toast("先在系统设置里开启「连点器」无障碍服务")
                return@setOnClickListener
            }
            svc.reloadFromPrefs()
            svc.pickPoints()
        }

        findViewById<Button>(R.id.btn_start).setOnClickListener {
            if (!save()) return@setOnClickListener
            val svc = TapService.instance
            if (svc == null) {
                toast("先在系统设置里开启「连点器」无障碍服务")
                return@setOnClickListener
            }
            svc.reloadFromPrefs()
            svc.start()
            toast("已开始连点（间隔 ${svc.intervalMs}ms）")
        }

        findViewById<Button>(R.id.btn_stop).setOnClickListener {
            TapService.instance?.stop()
            toast("已停止")
        }

        findViewById<Button>(R.id.btn_show_panel).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                toast("还没有悬浮窗权限，先点【悬浮窗权限】授权")
                return@setOnClickListener
            }
            val svc = TapService.instance
            if (svc == null) {
                toast("无障碍服务未连接：正在打开设置，请把「连点器」关掉再打开一次")
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                }
                return@setOnClickListener
            }
            svc.showOverlay()
            toast("已开启悬浮面板")
        }
    }

    override fun onResume() {
        super.onResume()
        // 面板被「关闭面板」藏掉后，回到本页自动叫回来；权限还在、服务还活着就能恢复。
        // 进程重启时无障碍服务可能稍晚才重新连上，所以再补两次。
        ensureOverlay()
        mainHandler.postDelayed({ ensureOverlay() }, 1000L)
        mainHandler.postDelayed({ ensureOverlay() }, 2500L)
        refreshState()
    }

    private fun ensureOverlay() {
        val svc = TapService.instance ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return
        svc.showOverlay()
    }

    private fun refreshState() {
        val accOn = isAccessibilityEnabled()
        val overlayOn = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
        val svc = TapService.instance

        val sb = StringBuilder()
        sb.append(if (accOn) "无障碍：✓ 已开启" else "无障碍：✗ 未开启")
        sb.append("    ")
        sb.append(if (overlayOn) "悬浮窗：✓ 已授权" else "悬浮窗：✗ 未授权")
        sb.append("\n服务实例：")
        sb.append(if (svc != null) "✓ 已连接" else "✗ 未连接")
        if (svc != null) {
            sb.append("    运行中：")
            sb.append(if (svc.running) "是" else "否")
        }
        sb.append("\n悬浮面板：")
        sb.append(if (svc != null && svc.isOverlayVisible()) "✓ 显示中" else "✗ 未显示（点上方【开启面板】）")
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        sb.append("\n版本：").append(ver)
        tvState.text = sb.toString()

        tvLog.text = buildString {
            appendLine("操作顺序：")
            appendLine("1. 开无障碍服务（系统设置 → 无障碍 → 已下载的服务 → 连点器）")
            appendLine("2. 授权悬浮窗")
            appendLine("3. 进游戏，点悬浮面板【取点】，点一下要连点的位置")
            appendLine("4. 面板上 +/- 调间隔，【开始】")
            appendLine()
            appendLine("面板被【关闭面板】藏掉后：回到本页会自动重新显示，")
            appendLine("也可以点上方【开启面板】手动打开。")
            appendLine()
            appendLine("提示：间隔越接近「按住+10ms」越快；")
            appendLine("间隔 <60ms 时部分机型/游戏会丢点击。")
        }
    }

    /** 通过系统安全的设置项判断本 App 的无障碍服务有没有被勾上 */
    private fun isAccessibilityEnabled(): Boolean {
        val expected = "$packageName/${TapService::class.java.name}"
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        if (TextUtils.isEmpty(enabled)) return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        for (item in splitter) {
            if (item.equals(expected, ignoreCase = true)) return true
        }
        return TapService.instance != null
    }

    private fun loadFromPrefs() {
        etInterval.setText(prefs.getLong(TapService.K_INTERVAL, 120L).toString())
        etHold.setText(prefs.getLong(TapService.K_HOLD, 40L).toString())
        etPoints.setText(
            prefs.getString(TapService.K_POINTS, "540,1200") ?: "540,1200"
        )
        etJitter.setText(prefs.getLong(TapService.K_JITTER, 0L).toString())
        etPosJitter.setText(prefs.getInt(TapService.K_POS_JITTER, 0).toString())
        etMaxClicks.setText(prefs.getInt(TapService.K_MAX_CLICKS, 0).toString())
        etDelay.setText(prefs.getLong(TapService.K_DELAY, 0L).toString())
        cbVolumeKey.isChecked = prefs.getBoolean(TapService.K_VOLUME_KEY, true)
    }

    /** 读界面 → 校验 → 落盘 → 同步给正在跑的服务。校验失败返回 false */
    private fun save(): Boolean {
        val interval = etInterval.text.toString().trim().toLongOrNull()
        if (interval == null || interval < PresetStore.MIN_INTERVAL || interval > PresetStore.MAX_INTERVAL) {
            toast("间隔请填 ${PresetStore.MIN_INTERVAL} ~ ${PresetStore.MAX_INTERVAL} 之间的整数（单位毫秒）")
            return false
        }
        val hold = etHold.text.toString().trim().toLongOrNull()
        if (hold == null || hold < 1 || hold > 400) {
            toast("按住时长请填 1 ~ 400 之间的整数（单位毫秒）")
            return false
        }
        val pts = TapService.parsePoints(etPoints.text.toString())
        if (pts.isEmpty()) {
            toast("坐标格式不对，示例：540,1200   多点：540,1200;800,300")
            return false
        }
        // 高级项：填错不拦，按范围夹一下
        val jitter = etJitter.text.toString().trim().toLongOrNull()?.coerceIn(0L, 2000L) ?: 0L
        val posJ = etPosJitter.text.toString().trim().toIntOrNull()?.coerceIn(0, 100) ?: 0
        val maxC = etMaxClicks.text.toString().trim().toIntOrNull()?.coerceIn(0, 999999) ?: 0
        val delay = etDelay.text.toString().trim().toLongOrNull()?.coerceIn(0L, 60000L) ?: 0L
        val volKey = cbVolumeKey.isChecked

        prefs.edit()
            .putLong(TapService.K_INTERVAL, interval)
            .putLong(TapService.K_HOLD, hold)
            .putString(TapService.K_POINTS, TapService.pointsToString(pts))
            .putLong(TapService.K_JITTER, jitter)
            .putInt(TapService.K_POS_JITTER, posJ)
            .putInt(TapService.K_MAX_CLICKS, maxC)
            .putLong(TapService.K_DELAY, delay)
            .putBoolean(TapService.K_VOLUME_KEY, volKey)
            .apply()

        TapService.instance?.let {
            it.intervalMs = interval
            it.holdMs = hold
            it.points = pts.toMutableList()
            it.jitterMs = jitter
            it.posJitter = posJ
            it.maxClicks = maxC
            it.startDelayMs = delay
            it.volumeKeyToggle = volKey
            it.overlay?.refresh()
        }
        refreshState()
        return true
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------------- 方案 ----------------

    private fun updatePresetUi() {
        tvPresetSlot.text = "方案 ${presetSlot + 1} ▾"
        val p = presets.getOrNull(presetSlot)
        tvPresetInfo.text = if (p != null) {
            "方案${presetSlot + 1}：间隔 ${p.intervalMs} ms / 按住 ${p.holdMs} ms"
        } else {
            ""
        }
    }

    /** 把当前选中方案填进输入框并立即生效 */
    private fun loadPreset() {
        val p = presets.getOrNull(presetSlot) ?: return
        etInterval.setText(p.intervalMs.toString())
        etHold.setText(p.holdMs.toString())
        if (save()) toast("已载入方案 ${presetSlot + 1}")
    }

    /** 把输入框里的间隔/按住存进当前选中方案 */
    private fun savePreset() {
        val interval = etInterval.text.toString().trim().toLongOrNull()
        if (interval == null || interval < PresetStore.MIN_INTERVAL || interval > PresetStore.MAX_INTERVAL) {
            toast("间隔请填 ${PresetStore.MIN_INTERVAL} ~ ${PresetStore.MAX_INTERVAL} 之间的整数（毫秒）")
            return
        }
        val hold = etHold.text.toString().trim().toLongOrNull()
        if (hold == null || hold < PresetStore.MIN_HOLD || hold > PresetStore.MAX_HOLD) {
            toast("按住时长请填 ${PresetStore.MIN_HOLD} ~ ${PresetStore.MAX_HOLD} 之间的整数（毫秒）")
            return
        }
        presets[presetSlot] = Preset(interval, hold)
        PresetStore.save(this, presets)
        updatePresetUi()
        toast("已存为方案 ${presetSlot + 1}")
    }
}
