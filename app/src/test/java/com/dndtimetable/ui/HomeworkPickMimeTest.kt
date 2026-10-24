package com.dndtimetable.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 作答页 `<input type=file accept>` → 系统选择器 MIME 的纯逻辑单测。 */
class HomeworkPickMimeTest {

    @Test
    fun `无 accept 时用任意类型`() {
        assertEquals("*/*", normalizeAcceptMime(null))
        assertEquals("*/*", normalizeAcceptMime(emptyArray()))
        assertEquals("*/*", normalizeAcceptMime(arrayOf("")))
    }

    @Test
    fun `标准 MIME 原样使用`() {
        assertEquals("image/*", normalizeAcceptMime(arrayOf("image/*")))
        assertEquals("application/pdf", normalizeAcceptMime(arrayOf("application/pdf")))
        assertEquals("video/*", normalizeAcceptMime(arrayOf("video/*")))
    }

    @Test
    fun `扩展名归一为 MIME`() {
        assertEquals("image/*", normalizeAcceptMime(arrayOf(".jpg")))
        assertEquals("image/*", normalizeAcceptMime(arrayOf("PNG")))
        assertEquals("application/pdf", normalizeAcceptMime(arrayOf(".pdf")))
        assertEquals("audio/*", normalizeAcceptMime(arrayOf(".mp3")))
        assertEquals("*/*", normalizeAcceptMime(arrayOf(".unknown")))
    }

    @Test
    fun `多类型取公共大类`() {
        assertEquals("image/*", normalizeAcceptMime(arrayOf("image/jpeg,image/png")))
        assertEquals("image/*", normalizeAcceptMime(arrayOf(".jpg,.png,.webp")))
        assertEquals("*/*", normalizeAcceptMime(arrayOf("image/png,application/pdf")))
    }
}
