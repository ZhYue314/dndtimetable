package com.dndtimetable.system

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun versionCompare() {
        assertTrue(UpdateChecker.isNewer("0.3.0", "0.2.0"))
        assertTrue(UpdateChecker.isNewer("0.10.0", "0.9.0"))
        assertTrue(UpdateChecker.isNewer("1.0.0", "0.9.9"))
        assertTrue(UpdateChecker.isNewer("0.2.1", "0.2"))
        assertFalse(UpdateChecker.isNewer("0.2.0", "0.2.0"))
        assertFalse(UpdateChecker.isNewer("0.1.9", "0.2.0"))
        assertFalse(UpdateChecker.isNewer("0.2", "0.2.0"))   // 段缺失按 0，不算新
    }

    @Test
    fun sameMinorOfficialBeatsTestIteration() {
        // 规范 §1.11 / P1-19：同一 X.Y 下正式版压过测试迭代号（1.2 > 1.2.01-test），
        // 否则已装测试版的用户永远收不到该正式版。
        assertTrue(UpdateChecker.isNewer("1.2", "1.2.01-test"))
        assertFalse(UpdateChecker.isNewer("1.2.01-test", "1.2"))
        assertTrue(UpdateChecker.isNewer("1.1", "1.1.04-test"))
        // 不同 X.Y 仍按数值段比较：1.3.01-test 比 1.2 新（测试通道内部迭代）
        assertTrue(UpdateChecker.isNewer("1.3.01-test", "1.2"))
    }

    @Test
    fun verifyPackageIntegrity() {
        val f = File.createTempFile("update", ".apk")
        try {
            f.writeBytes(byteArrayOf(1, 2, 3, 4))
            assertTrue(UpdateChecker.verify(f, 4L, null))
            assertFalse(UpdateChecker.verify(f, 5L, null))            // 半包：大小不符
            assertFalse(UpdateChecker.verify(f, 4L, "0".repeat(64)))  // 哈希不符
            assertTrue(UpdateChecker.verify(f, null, null))           // 无校验值（GitHub 兜底源）视为通过
            assertFalse(UpdateChecker.verify(File(f.parentFile, "no-such.apk"), 4L, null))
        } finally {
            f.delete()
        }
    }

    @Test
    fun versionCompareWithSuffix() {
        // 测试后缀不参与数值段：1.1-test 的数值核心是 1.1
        assertTrue(UpdateChecker.isNewer("1.1-test", "1.0"))
        assertTrue(UpdateChecker.isNewer("1.2-test", "1.1"))
        // 同号：正式 > 测试（1.1-test 是 1.1 的候选包，正式发布后即作废）
        assertTrue(UpdateChecker.isNewer("1.1", "1.1-test"))
        assertTrue(UpdateChecker.isNewer("1.2", "1.1-test"))
        assertFalse(UpdateChecker.isNewer("1.1-test", "1.1"))
        assertFalse(UpdateChecker.isNewer("1.1-test", "1.1-test"))
    }

    @Test
    fun pickOptionsCases() {
        fun latest(v: String, repo: String = UpdateChecker.REPO) = UpdateChecker.Latest(v, repo)
        val official = latest("1.1")
        val test12 = latest("1.2-test", UpdateChecker.TEST_REPO)
        // 1）当前 1.0，正式 1.1 + 测试 1.2-test → 两个都给，降序（用户二选一）
        assertEquals(
            listOf("1.2-test", "1.1"),
            UpdateChecker.pickOptions(official, test12, "1.0").map { it.version }
        )
        // 2）只有测试 1.1-test → 只给测试
        assertEquals(
            listOf("1.1-test"),
            UpdateChecker.pickOptions(null, latest("1.1-test", UpdateChecker.TEST_REPO), "1.0").map { it.version }
        )
        // 3）同号：正式 1.1 + 测试 1.1-test → 测试被压制，只给正式
        assertEquals(
            listOf("1.1"),
            UpdateChecker.pickOptions(official, latest("1.1-test", UpdateChecker.TEST_REPO), "1.0").map { it.version }
        )
        // 4）正式更高（1.2）+ 测试较旧（1.1-test）→ 只给正式
        assertEquals(
            listOf("1.2"),
            UpdateChecker.pickOptions(latest("1.2"), latest("1.1-test", UpdateChecker.TEST_REPO), "1.0").map { it.version }
        )
        // 5）正式已与当前相同，测试更新 → 只给测试
        assertEquals(
            listOf("1.2-test"),
            UpdateChecker.pickOptions(official, test12, "1.1").map { it.version }
        )
        // 6）都不比当前新（含 1.2 正式 + 1.2-test 对 1.2 正式）→ 空
        assertEquals(
            emptyList<String>(),
            UpdateChecker.pickOptions(latest("1.2"), latest("1.2-test", UpdateChecker.TEST_REPO), "1.2").map { it.version }
        )
        // 7）测试仓库传了不带 -test 的版本（违反纪律）→ 忽略
        assertEquals(
            emptyList<String>(),
            UpdateChecker.pickOptions(null, latest("1.2", UpdateChecker.TEST_REPO), "1.0").map { it.version }
        )
        // 8）双源全失败 → 空
        assertEquals(
            emptyList<String>(),
            UpdateChecker.pickOptions(null, null, "1.0").map { it.version }
        )
    }

    @Test
    fun locationTag() {
        // 源 1（302 Location）→ tag 提取：绝对/相对地址都要能解出 tag
        assertEquals("v1.0", UpdateChecker.tagFromLocation(
            "https://github.com/ZhYue314/dndtimetable/releases/download/v1.0/app-release.apk"))
        assertEquals("v1.0", UpdateChecker.tagFromLocation(
            "/ZhYue314/dndtimetable/releases/download/v1.0/app-release.apk"))
        assertNull(UpdateChecker.tagFromLocation(null))
        assertNull(UpdateChecker.tagFromLocation("https://example.com/foo/bar"))
        assertNull(UpdateChecker.tagFromLocation("https://github.com/x/y/releases/download//a.apk"))
    }
}
