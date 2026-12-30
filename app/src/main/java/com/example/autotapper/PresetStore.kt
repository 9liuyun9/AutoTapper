package com.example.autotapper

import android.content.Context

/** 一个方案：间隔 + 按住时长 */
data class Preset(val intervalMs: Long, val holdMs: Long)

/**
 * 方案的持久化。
 * 存储格式： "100,40;200,50;500,60;10000,50"（interval,hold 用逗号，多个用分号）
 * 读的时候缺的槽位用默认值补齐，保证永远是 4 个。
 */
object PresetStore {

    const val COUNT = 4

    const val MIN_INTERVAL = 10L
    const val MAX_INTERVAL = 10000L
    const val MIN_HOLD = 1L
    const val MAX_HOLD = 400L

    private const val KEY = "presets"

    fun defaults(): List<Preset> = listOf(
        Preset(100L, 40L),   // 1 快速连点
        Preset(200L, 50L),   // 2 常规
        Preset(500L, 60L),   // 3 慢速采集
        Preset(10000L, 50L)  // 4 超长间隔
    )

    fun load(ctx: Context): MutableList<Preset> {
        val sp = ctx.getSharedPreferences(TapService.PREFS, Context.MODE_PRIVATE)
        val out = parse(sp.getString(KEY, null))
        val def = defaults()
        var i = 0
        while (out.size < COUNT) {
            out.add(def[i % def.size])
            i++
        }
        while (out.size > COUNT) out.removeAt(out.size - 1)
        return out
    }

    fun save(ctx: Context, list: List<Preset>) {
        ctx.getSharedPreferences(TapService.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, serialize(list))
            .apply()
    }

    fun parse(raw: String?): MutableList<Preset> {
        val out = mutableListOf<Preset>()
        if (raw.isNullOrBlank()) return out
        for (seg in raw.split(';')) {
            val t = seg.trim()
            if (t.isEmpty()) continue
            val parts = t.split(',')
            if (parts.size < 2) continue
            val i = parts[0].trim().toLongOrNull() ?: continue
            val h = parts[1].trim().toLongOrNull() ?: continue
            if (i < MIN_INTERVAL || i > MAX_INTERVAL) continue
            if (h < MIN_HOLD || h > MAX_HOLD) continue
            out.add(Preset(i, h))
        }
        return out
    }

    fun serialize(list: List<Preset>): String =
        list.joinToString(";") { "${it.intervalMs},${it.holdMs}" }
}
