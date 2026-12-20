package com.luolit.app.core.data

import com.luolit.app.core.model.Exam
import com.luolit.app.core.model.GradeItem
import com.luolit.app.core.model.GradeStat
import com.luolit.app.core.model.GradeTerm
import com.luolit.app.core.model.Grades
import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.Snapshot
import com.luolit.app.core.model.Term
import com.luolit.app.core.model.TimetableData
import com.luolit.app.core.model.User
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.WeekDay
import com.luolit.app.core.data.jw.DataService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileSnapshotStorageTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun storage(file: File = File(temp.root, "snapshot.json")) = FileSnapshotStorage(file)

    private fun sampleSnapshot(staleStat: GradeStat = GradeStat()): Snapshot {
        val item = GradeItem(course = "高等数学", credit = 4.0, score = 92.0, gp = 4.1)
        val lesson = Lesson(
            date = "2026-12-04",
            weekday = 5,
            startTime = "08:00",
            endTime = "09:40",
            startSection = 1,
            endSection = 2,
            periods = 2,
            course = "高等数学",
            teacher = "张老师",
            place = "A101",
            week = 12,
        )
        val data = TimetableData(
            term = Term("2026-2027-1", "2026-2027-1"),
            currentWeek = 12,
            today = "2026-12-04",
            weeks = listOf(
                Week(
                    no = 12,
                    monday = "2026-11-30",
                    sunday = "2026-12-06",
                    days = listOf(WeekDay("2026-12-04", 5)),
                    lessons = listOf(lesson),
                ),
            ),
            grades = Grades(
                terms = listOf(GradeTerm("2026-2027-1", "2026-2027-1", listOf(item), staleStat)),
                stat = staleStat,
            ),
            exams = listOf(
                Exam(
                    date = "2027-01-08",
                    startTime = "09:00",
                    endTime = "11:00",
                    course = "高等数学",
                    place = "A101",
                    term = "2026-2027-1",
                ),
            ),
        )
        return Snapshot(data, User("李小明", "B24000001"))
    }

    @Test
    fun `写入后能完整读回课表考试与用户`() {
        val target = storage()
        assertTrue(target.write(sampleSnapshot()))

        val restored = target.read()
        assertNotNull(restored)
        assertEquals("李小明", restored!!.user.name)
        assertEquals("高等数学", restored.data.weeks.single().lessons.single().course)
        assertEquals("A101", restored.data.exams.single().place)
        assertEquals("2026-2027-1", restored.data.term.code)
    }

    @Test
    fun `读回时按当前口径重算统计`() {
        val target = storage()
        assertTrue(target.write(sampleSnapshot(GradeStat(courses = 99, credit = 999.0))))

        val stat = target.read()!!.data.grades.stat
        assertEquals(1, stat.courses)
        assertEquals(4.0, stat.credit, 1e-6)
        assertEquals(92.0, stat.avg!!, 1e-6)
        assertEquals(4.1, stat.gpa!!, 1e-6)
        assertEquals(1, stat.excellent)
    }

    @Test
    fun `旧快照缺新增字段时仍能读取课表并重算成绩`() {
        val file = File(temp.root, "legacy.json")
        file.writeText(
            """
            {
              "data": {
                "weeks": [
                  {
                    "no": 1,
                    "monday": "2026-09-07",
                    "sunday": "2026-09-13",
                    "days": [{"date": "2026-09-07", "weekday": 1}],
                    "lessons": [
                      {
                        "date": "2026-09-07", "weekday": 1, "startTime": "08:00", "endTime": "09:40",
                        "startSection": 1, "endSection": 2, "periods": 2,
                        "course": "高等数学", "teacher": "张老师", "place": "A101"
                      }
                    ]
                  }
                ],
                "grades": {
                  "terms": [
                    {
                      "name": "2025-2026-2",
                      "label": "2025-2026-2",
                      "items": [
                        {"course": "高等数学", "credit": 4.0, "score": 91.0, "gp": 4.0}
                      ],
                      "stat": {"courses": 0, "credit": 0.0}
                    }
                  ],
                  "stat": {"courses": 0, "credit": 0.0}
                }
              },
              "user": {"name": "李小明", "id": "B24000001"}
            }
            """.trimIndent(),
        )

        val restored = storage(file).read()
        assertNotNull(restored)
        assertEquals("李小明", restored!!.user.name)
        assertEquals(0, restored.data.currentWeek)
        val lesson = restored.data.weeks.single().lessonsOn("2026-09-07").single()
        assertEquals("高等数学", lesson.course)
        assertEquals("08:00", lesson.startTime)
        assertEquals("A101", lesson.place)
        assertEquals(0, lesson.week)
        assertEquals(1, restored.data.grades.stat.courses)
        assertEquals(91.0, restored.data.grades.stat.avg!!, 1e-6)
    }

    @Test
    fun `文件不存在时返回空`() {
        assertNull(storage(File(temp.root, "missing.json")).read())
    }

    @Test
    fun `文件损坏时按无缓存处理`() {
        val file = File(temp.root, "broken.json")
        file.writeText("{ 这不是快照 JSON")

        assertNull(storage(file).read())
    }

    @Test
    fun `清空后文件不存在且再次读取为空`() {
        val target = storage()
        assertTrue(target.write(sampleSnapshot()))
        assertTrue(target.clear())
        assertNull(target.read())
    }

    @Test
    fun `已存在的快照可以完整替换`() {
        val target = storage()
        val original = sampleSnapshot()
        val replacement = original.copy(data = original.data.copy(exams = emptyList()))
        assertTrue(target.write(original))
        assertTrue(target.write(replacement))
        assertEquals(emptyList<Exam>(), target.read()?.data?.exams)
    }

    @Test
    fun `同账号保留未更新的考试且接受成功返回的空学期`() {
        val cached = sampleSnapshot()
        val term = cached.data.exams.single().term
        val historicalExam = cached.data.exams.single().copy(term = "2025-2026-2")
        val history = cached.copy(data = cached.data.copy(exams = cached.data.exams + historicalExam))
        val current = cached.copy(data = cached.data.copy(exams = emptyList()))
        val result = DataService.RefreshResult(current, setOf(term))

        assertEquals(listOf(historicalExam), result.withCachedExams(history).data.exams)
        assertEquals(emptyList<Exam>(), result.withCachedExams(history.copy(user = User("其他人", "B01"))).data.exams)
    }
}
