package com.dndtimetable.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 作业归档（M100）纯逻辑单测：课程归档 / 单条归档 / 恢复 / 落盘编解码。 */
class HomeworkArchiveTest {

    private fun item(
        course: String = "高等数学",
        title: String = "第十次作业",
        status: String = "未提交",
        leftTime: String = "剩余 3 天",
        raw: String = ""
    ) = HomeworkItem(course, title, status, leftTime, raw)

    @Test
    fun `归档课程后该课作业全部隐藏（其他课不受影响）`() {
        val math1 = item(course = "高等数学", title = "第十次作业")
        val math2 = item(course = "高等数学", title = "第十一次作业", status = "已完成", leftTime = "")
        val physics = item(course = "大学物理", title = "实验报告")
        val archive = HomeworkArchiveState().archiveCourse("高等数学")
        val kept = archive.filter(listOf(math1, math2, physics))
        assertEquals(listOf("大学物理"), kept.map { it.course })
        assertTrue(archive.isArchived(math1))
        assertFalse(archive.isArchived(physics))
    }

    @Test
    fun `归档单条作业只隐藏这一条`() {
        val a = item(course = "高等数学", title = "第十次作业")
        val b = item(course = "高等数学", title = "第十一次作业")
        val archive = HomeworkArchiveState().archiveItem(a)
        val kept = archive.filter(listOf(a, b))
        assertEquals(listOf("第十一次作业"), kept.map { it.title })
        assertEquals(1, archive.items.size)
        assertEquals("高等数学|第十次作业", archive.archivedItemKey(a))
    }

    @Test
    fun `恢复课程与作业`() {
        val a = item(course = "高等数学", title = "第十次作业")
        val archive = HomeworkArchiveState()
            .archiveCourse("高等数学")
            .archiveItem(a)
        assertEquals(2, archive.count)
        val restored = archive.restoreCourse("高等数学")
        assertFalse(restored.courses.containsKey("高等数学"))
        // 单条归档还在（课程恢复后这条仍然隐藏）
        assertTrue(restored.isArchived(a))
        val empty = restored.restoreItem(archive.archivedItemKey(a))
        assertTrue(empty.isEmpty)
        assertEquals(1, empty.filter(listOf(a)).size)
    }

    @Test
    fun `课程归档条目里的当前条数`() {
        val archive = HomeworkArchiveState().archiveCourse("高等数学")
        val list = listOf(
            item(course = "高等数学", title = "一"),
            item(course = "高等数学", title = "二"),
            item(course = "大学物理", title = "三")
        )
        assertEquals(2, archive.courseItemCount(list, "高等数学"))
        assertEquals(0, archive.courseItemCount(list, "没有这门课"))
    }

    @Test
    fun `encode decode 往返`() {
        val archive = HomeworkArchiveState()
            .archiveCourse("高等数学")
            .archiveCourse("大学物理")
            .archiveItem(item(course = "数据结构", title = "第三章 特殊线性表"))
        val decoded = HomeworkArchiveState.decode(archive.encode())
        assertEquals(setOf("高等数学", "大学物理"), decoded.courses.keys)
        assertEquals(1, decoded.items.size)
        val restored = decoded.items.values.first()
        assertEquals("数据结构", restored.course)
        assertEquals("第三章 特殊线性表", restored.title)
        assertEquals(archive.count, decoded.count)
    }

    @Test
    fun `decode 坏数据或空值返回空归档`() {
        assertTrue(HomeworkArchiveState.decode(null).isEmpty)
        assertTrue(HomeworkArchiveState.decode("").isEmpty)
        assertTrue(HomeworkArchiveState.decode("not json").isEmpty)
        assertTrue(HomeworkArchiveState.decode("{}").isEmpty)
    }

    @Test
    fun `历史条目顺序：课程按名、作业按归档时间新到旧`() {
        val archive = HomeworkArchiveState()
            .archiveCourse("大学物理")
            .archiveCourse("高等数学")
            .copy(
                items = mapOf(
                    "A|旧" to ArchivedHomework("A", "旧", archivedAt = 100L),
                    "B|新" to ArchivedHomework("B", "新", archivedAt = 200L)
                )
            )
        assertEquals(listOf("大学物理", "高等数学"), archive.historyCourses())
        assertEquals(listOf("新", "旧"), archive.historyItems().map { it.title })
    }

    @Test
    fun `撤销恢复用课程名加作业名重新归档（不需要原列表项）`() {
        val archive = HomeworkArchiveState().archiveItem(course = "数据结构", title = "实验一")
        assertTrue(archive.items.containsKey("数据结构|实验一"))
        val restored = archive.restoreItem("数据结构|实验一")
        assertTrue(restored.isEmpty)
        val undone = restored.archiveItem(course = "数据结构", title = "实验一")
        assertTrue(undone.items.containsKey("数据结构|实验一"))
    }

    @Test
    fun `plus 合并归档（撤销全部恢复用）`() {
        val before = HomeworkArchiveState()
            .archiveCourse("高等数学")
            .archiveItem(course = "数据结构", title = "实验一")
        val current = HomeworkArchiveState().archiveCourse("大学物理")
        val merged = current + before
        assertEquals(setOf("高等数学", "大学物理"), merged.courses.keys)
        assertTrue(merged.items.containsKey("数据结构|实验一"))
    }

    @Test
    fun `自动归档没作业的课程后作业隐藏且不覆盖手动归档`() {
        val a = item(course = "大学物理上", title = "第一章")
        val b = item(course = "贵州省情", title = "调研报告")
        val archive = HomeworkArchiveState()
            .archiveCourseAuto("大学物理上", at = 1000L)
            .archiveCourseAuto("贵州省情", at = 2000L)
        // 手动归档过的课不会被自动归档改写成自动状态
        val manual = HomeworkArchiveState().archiveCourse("高等数学").archiveCourseAuto("高等数学", at = 3000L)
        assertTrue(manual.isManualArchived("高等数学"))
        assertFalse(manual.isAutoArchived("高等数学"))
        // 自动归档同样隐藏作业、计入历史
        assertTrue(archive.isArchived(a))
        assertTrue(archive.isArchived(b))
        assertEquals(listOf("大学物理上", "贵州省情"), archive.historyCourses())
        assertEquals(2, archive.count)
        // 有作业后自动恢复（手动归档不受影响）
        val restored = archive.restoreAutoCourse("大学物理上")
        assertFalse(restored.isArchived(a))
        assertTrue(restored.isArchived(b))
    }

    @Test
    fun `自动归档课程 7 天后才复查，复查无作业刷新计时`() {
        val at = 1_700_000_000_000L
        val day = 24L * 3600 * 1000
        val s = HomeworkArchiveState().archiveCourseAuto("贵州省情", at = at)
        assertTrue(s.autoCoursesDue(at + 6 * day).isEmpty())
        assertEquals(setOf("贵州省情"), s.autoCoursesDue(at + 7 * day))
        // 复查仍没作业：刷新确认时间，重新计时 7 天
        val refreshed = s.archiveCourseAuto("贵州省情", at = at + 7 * day)
        assertTrue(refreshed.autoCoursesDue(at + 13 * day).isEmpty())
        assertEquals(setOf("贵州省情"), refreshed.autoCoursesDue(at + 14 * day))
        // 手动归档的课程永远不复查
        val manual = HomeworkArchiveState().archiveCourse("高等数学")
        assertTrue(manual.autoCoursesDue(at + 30 * day).isEmpty())
    }

    @Test
    fun `自动归档课程可转为手动归档并可撤销回自动归档`() {
        val at = 1_700_000_000_000L
        val day = 24L * 3600 * 1000
        val auto = HomeworkArchiveState().archiveCourseAuto("贵州省情", at = at)
        // 正向：archiveCourse 把自动归档改成手动归档（之后不再复查）
        val manual = auto.archiveCourse("贵州省情")
        assertTrue(manual.isManualArchived("贵州省情"))
        assertFalse(manual.isAutoArchived("贵州省情"))
        assertTrue(manual.autoCoursesDue(at + 30 * day).isEmpty())
        // 撤销：退回自动归档，重新按 7 天复查
        val back = manual.revertManualizeToAuto("贵州省情", at = at)
        assertTrue(back.isAutoArchived("贵州省情"))
        assertFalse(back.isManualArchived("贵州省情"))
        assertEquals(setOf("贵州省情"), back.autoCoursesDue(at + 7 * day))
    }

    @Test
    fun `自动归档的编解码往返（旧版格式无 autoCourses 也能读）`() {
        val archive = HomeworkArchiveState()
            .archiveCourse("高等数学")
            .archiveCourseAuto("贵州省情", at = 1700_000_000_000L)
            .archiveItem(course = "数据结构", title = "实验一")
        val decoded = HomeworkArchiveState.decode(archive.encode())
        assertEquals(setOf("高等数学"), decoded.courses.keys)
        assertEquals(setOf("贵州省情"), decoded.autoCourses.keys)
        assertEquals(1700_000_000_000L, decoded.autoCourses["贵州省情"])
        assertEquals(1, decoded.items.size)
        assertEquals(3, decoded.count)

        val oldFormat = """{"version":1,"courses":["大学物理"],"items":[]}"""
        val legacy = HomeworkArchiveState.decode(oldFormat)
        assertEquals(setOf("大学物理"), legacy.courses.keys)
        assertTrue(legacy.autoCourses.isEmpty())
    }

    @Test
    fun `撤销全部恢复时自动归档也一起加回来`() {
        val before = HomeworkArchiveState().archiveCourseAuto("贵州省情", at = 1000L)
        val restored = HomeworkArchiveState().archiveCourseAuto("大学物理上", at = 2000L) + before
        assertTrue(restored.autoCourses.keys.containsAll(listOf("贵州省情", "大学物理上")))
    }

    // ---------- M108：恢复出来的空课程 / 排序 ----------

    @Test
    fun `恢复自动归档的空课程会进入保留列表且不会被再次自动归档`() {
        val auto = HomeworkArchiveState().archiveCourseAuto("贵州省情", at = 1000L)
        val restored = auto.restoreCourse("贵州省情")
        assertFalse(restored.isCourseArchived("贵州省情"))
        assertTrue(restored.isKept("贵州省情"))
        assertEquals(listOf("贵州省情"), restored.keptCourseNames())
        // 保留的空课程不会被再次自动归档
        val again = restored.archiveCourseAuto("贵州省情", at = 2000L)
        assertFalse(again.isAutoArchived("贵州省情"))
        assertTrue(again.isKept("贵州省情"))
        // 手动归档会清掉保留标记
        val archived = again.archiveCourse("贵州省情")
        assertTrue(archived.isManualArchived("贵州省情"))
        assertFalse(archived.isKept("贵州省情"))
        // 有作业后取消保留
        assertFalse(restored.unkeepCourse("贵州省情").isKept("贵州省情"))
    }

    @Test
    fun `保留的空课程编解码往返，且与归档状态互斥`() {
        val kept = HomeworkArchiveState().keepCourse("贵州省情").keepCourse("大学物理上")
        val decoded = HomeworkArchiveState.decode(kept.encode())
        assertEquals(setOf("贵州省情", "大学物理上"), decoded.keptCourses.keys)
        assertTrue(decoded.isEmpty)   // 保留不算归档
        // 同一门课同时出现在保留和归档里时，归档优先（decode 过滤保留）
        val both = HomeworkArchiveState(
            keptCourses = mapOf("贵州省情" to "贵州省情"),
            autoCourses = mapOf("贵州省情" to 1000L)
        )
        val dd = HomeworkArchiveState.decode(both.encode())
        assertTrue(dd.isAutoArchived("贵州省情"))
        assertFalse(dd.isKept("贵州省情"))
    }

    @Test
    fun `已归档列表：自动归档的课程排在手动归档的上面，各自按拼音排序`() {
        val archive = HomeworkArchiveState()
            .archiveCourse("大学物理")
            .archiveCourseAuto("贵州省情", at = 1000L)
            .archiveCourseAuto("计算机导论", at = 2000L)
        // 自动（贵州省情 g、计算机导论 j）在前；手动（大学物理 d）在后
        assertEquals(listOf("贵州省情", "计算机导论", "大学物理"), archive.historyCourses())
    }
}
