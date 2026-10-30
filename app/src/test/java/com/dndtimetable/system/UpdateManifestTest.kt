package com.dndtimetable.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestTest {
    @Test
    fun parseManifest() {
        val p = UpdateManifest.parse(
            """
            {"version":"v1.1.05-test","notes":"修复更新下载慢","size":1997298,
             "sha256":"ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789",
             "urls":["https://ignored.example/a.apk"]}
            """.trimIndent()
        )!!
        assertEquals("1.1.05-test", p.version)
        assertEquals("修复更新下载慢", p.notes)
        assertEquals(1997298L, p.size)
        // sha256 统一小写，方便和解压出来的哈希比较
        assertTrue(p.sha256!!.startsWith("abcdef0"))
    }

    @Test
    fun parseMinimalAndDefaults() {
        val p = UpdateManifest.parse("""{"version":"1.2"}""")!!
        assertEquals("1.2", p.version)
        assertNull(p.notes)
        assertNull(p.size)
        assertNull(p.sha256)
    }

    @Test
    fun rejectInvalidManifests() {
        assertNull(UpdateManifest.parse(""))
        assertNull(UpdateManifest.parse("not json"))
        assertNull(UpdateManifest.parse("""{"notes":"缺版本"}"""))
        assertNull(UpdateManifest.parse("""{"version":"1.2","sha256":"abc"}""")?.sha256)
    }

    @Test
    fun downloadCandidatesOrder() {
        // 固定顺序：① Pages ② gh-proxy ③ GitHub Release
        val urls = UpdateChecker.downloadCandidates("ZhYue314/dndtimetable-test", "1.1.05-test")
        assertEquals(3, urls.size)
        assertEquals(
            "https://dndtimetable.pages.dev/apk/v1.1.05-test/app-release.apk",
            urls[0]
        )
        assertEquals(
            "https://gh-proxy.com/https://github.com/ZhYue314/dndtimetable-test/releases/download/v1.1.05-test/app-release.apk",
            urls[1]
        )
        assertEquals(
            "https://github.com/ZhYue314/dndtimetable-test/releases/download/v1.1.05-test/app-release.apk",
            urls[2]
        )
    }
}
