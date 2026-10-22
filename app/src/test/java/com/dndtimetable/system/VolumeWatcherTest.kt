package com.dndtimetable.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音量监听"自身操作回声"判定（matchesSelfOperation）纯逻辑测试。
 *
 * 回归背景：旧日志 68 次"检出音量变化"里 40 次紧邻前 1 秒内有自身 setStreamMute——
 * 自家写音量被自家 ContentObserver 当成用户操作，导致 mute→回调→再 mute 的拉锯与重复日志。
 * 修复后只忽略"与自身预期一致"的回调；用户随后按音量键（与预期不一致）仍然要重断言。
 */
class VolumeWatcherTest {

    @Test
    fun `与预期一致的静音回调视为自身操作`() {
        val exps = listOf(SelfOpExpectation(volume = null, muted = true, untilMs = 10_000))
        assertTrue(matchesSelfOperation(exps, volume = 11, muted = true, nowMs = 5_000))
    }

    @Test
    fun `与预期一致的音量回调视为自身操作`() {
        val exps = listOf(SelfOpExpectation(volume = 0, muted = null, untilMs = 10_000))
        assertTrue(matchesSelfOperation(exps, volume = 0, muted = false, nowMs = 5_000))
    }

    @Test
    fun `用户随后调高音量（与预期不符）仍然要重断言`() {
        val exps = listOf(SelfOpExpectation(volume = 0, muted = null, untilMs = 10_000))
        assertFalse(matchesSelfOperation(exps, volume = 30, muted = false, nowMs = 5_000))
    }

    @Test
    fun `过期预期不再生效`() {
        val exps = listOf(SelfOpExpectation(volume = 0, muted = null, untilMs = 10_000))
        assertFalse(matchesSelfOperation(exps, volume = 0, muted = true, nowMs = 10_000))
        assertFalse(matchesSelfOperation(exps, volume = 0, muted = true, nowMs = 11_000))
    }

    @Test
    fun `多个预期中命中任意一个即可`() {
        val exps = listOf(
            SelfOpExpectation(volume = null, muted = false, untilMs = 10_000),
            SelfOpExpectation(volume = 7, muted = null, untilMs = 10_000)
        )
        assertTrue(matchesSelfOperation(exps, volume = 11, muted = false, nowMs = 1_000))
        assertTrue(matchesSelfOperation(exps, volume = 7, muted = true, nowMs = 1_000))
        assertFalse(matchesSelfOperation(exps, volume = 7, muted = false, nowMs = 20_000))
    }

    @Test
    fun `没有自身操作预期时任何变化都按用户操作处理`() {
        assertFalse(matchesSelfOperation(emptyList(), volume = 0, muted = true, nowMs = 1_000))
    }
}
