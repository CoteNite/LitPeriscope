package com.luolit.app.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.luolit.app.core.data.sync.DavConfig
import com.luolit.app.core.data.sync.DavResponse
import com.luolit.app.core.data.sync.DavTransport
import com.luolit.app.core.data.sync.ExamRecords
import com.luolit.app.core.data.sync.ExamSync
import com.luolit.app.core.data.sync.RecordSync
import com.luolit.app.core.data.sync.SyncChannel
import com.luolit.app.core.data.sync.SyncCodec
import com.luolit.app.core.data.sync.WebDavClient
import com.luolit.app.core.model.Exam
import com.luolit.app.data.dav.DavController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DavRecordSyncTest {
    @Test
    fun `首次迁移遇到另一台设备抢先上传会重试 且离线删除能传到云端`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = Store(context)
        store.clearAll()
        val channel = SyncChannel.Exams
        fun exam(id: String) = Exam("2026-12-22", "09:00", "10:00", id, "A103", manual = true, id = id)
        val local = exam("local")
        val legacy = exam("legacy")
        val other = exam("other")
        assertTrue(store.writeManualExams(listOf(local)))

        var version = 1
        var current: String? = null
        val legacyBody = SyncCodec.encodeExams(ExamSync(at = 1, coverNext = "旧覆盖指令", exams = listOf(legacy)))
        val conditions = mutableListOf<String>()
        fun response(code: Int, body: String = "", headers: Map<String, String> = emptyMap()) =
            DavResponse(code, headers, body.toByteArray())
        val client = WebDavClient(DavConfig("https://example.test", "/test", "user", "pass"), DavTransport { request ->
            when (request.method) {
                "MKCOL" -> response(405)
                "PROPFIND" -> response(207, "<d:multistatus xmlns:d='DAV:'><d:href>/test/</d:href></d:multistatus>")
                "GET" -> when (request.url.substringAfterLast('/')) {
                    channel.file -> response(200, legacyBody)
                    channel.recordsFile -> current?.let { response(200, it, mapOf("ETag" to "\"v$version\"")) } ?: response(404)
                    else -> error("意外的同步文件")
                }
                "PUT" -> {
                    assertTrue(request.url.endsWith(channel.recordsFile))
                    val condition = request.headers["If-Match"] ?: request.headers.getValue("If-None-Match")
                    conditions += condition
                    if (current == null) {
                        current = RecordSync.encode(RecordSync.seed(ExamRecords.values(listOf(legacy, other)), 2))
                        version++
                        response(412)
                    } else {
                        assertEquals("\"v$version\"", condition)
                        current = request.body.toString(Charsets.UTF_8)
                        version++
                        response(204)
                    }
                }
                else -> error("意外的请求方法")
            }
        })

        val sync = DavController(store, this)
        sync.syncChannel(client, channel)
        assertEquals(listOf("*", "\"v2\""), conditions)
        assertEquals(setOf(local, legacy, other), store.readManualExams().toSet())

        assertTrue(store.writeManualExams(listOf(local, other)))
        sync.syncChannel(client, channel)
        val records = requireNotNull(RecordSync.decode(requireNotNull(current)))
        assertNull(records.getValue("id:legacy").value)
        assertEquals(setOf(local, other), ExamRecords.exams(records).toSet())
    }

    @Test
    fun `完全退出后迟到的网盘响应不会写回本机考试`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = Store(context)
        store.clearAll()
        val cloudExam = Exam("2026-12-22", "09:00", "10:00", "旧账号云端考试", "A103", manual = true, id = "exited")
        val body = RecordSync.encode(RecordSync.seed(ExamRecords.values(listOf(cloudExam)), 1))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transport = DavTransport { request ->
            when (request.method) {
                "GET" -> {
                    started.complete(Unit)
                    release.await()
                    DavResponse(200, mapOf("ETag" to "\"v1\""), body.toByteArray())
                }
                "PROPFIND" -> DavResponse(207, emptyMap(), "<multistatus xmlns='DAV:'/>".toByteArray())
                else -> error("意外的请求方法 ${request.method}")
            }
        }
        val controller = DavController(store, this)
        val client = WebDavClient(DavConfig("https://example.test", "/test", "user", "pass"), transport)
        val sync = launch { controller.syncChannel(client, SyncChannel.Exams) }
        started.await()
        controller.resetForFullLogout()
        store.clearAll()
        release.complete(Unit)
        sync.join()

        assertTrue(store.readManualExams().isEmpty())
    }

    @Test
    fun `网盘没有 ETag 时两台设备分别写入并能收到另一台设备的考试`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun device(name: String) = Store(object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(context.filesDir, "dav-test-$name").apply { mkdirs() }
            override fun getNoBackupFilesDir(): File = File(filesDir, "local").apply { mkdirs() }
            override fun getSharedPreferences(file: String, mode: Int) = context.getSharedPreferences("$name-$file", mode)
        })
        val first = device("tablet").also { it.clearAll() }
        val second = device("phone").also { it.clearAll() }
        val channel = SyncChannel.Exams
        fun exam(id: String) = Exam("2026-12-22", "09:00", "10:00", id, "A103", manual = true, id = id)
        val cloudExam = exam("original")
        val tabletExam = exam("added-on-tablet")
        val phoneExam = exam("added-on-phone")
        val baseline = RecordSync.encode(RecordSync.seed(ExamRecords.values(listOf(cloudExam)), 1))
        val files = mutableMapOf(channel.recordsFile to baseline)
        val transport = DavTransport { request ->
            val name = request.url.substringAfterLast('/')
            fun response(code: Int, body: String = "") = DavResponse(code, emptyMap(), body.toByteArray())
            when (request.method) {
                "MKCOL" -> response(405)
                "GET" -> files[name]?.let { response(200, it) } ?: response(404)
                "PROPFIND" -> response(207, "<multistatus xmlns='DAV:'><href>/dav/test/</href>" +
                    files.keys.joinToString("") { "<response><href>/dav/test/$it</href></response>" } + "</multistatus>")
                "PUT" -> {
                    assertTrue(channel.isWriterFile(name))
                    files[name] = request.body.toString(Charsets.UTF_8)
                    response(204)
                }
                else -> error("意外的请求方法")
            }
        }
        val client = WebDavClient(DavConfig("https://example.test", "/test", "user", "pass"), transport)
        val tablet = DavController(first, this)
        val phone = DavController(second, this)
        assertTrue(first.writeManualExams(listOf(tabletExam)))
        assertTrue(second.writeManualExams(listOf(phoneExam)))

        assertNull(tablet.syncChannel(client, channel).error)
        assertNull(phone.syncChannel(client, channel).error)
        assertTrue(tablet.syncChannel(client, channel).imported)
        assertEquals(setOf(cloudExam, tabletExam, phoneExam), second.readManualExams().toSet())
        assertEquals(second.readManualExams().toSet(), first.readManualExams().toSet())
        assertEquals(baseline, files[channel.recordsFile])
        assertEquals(2, files.keys.count(channel::isWriterFile))
    }
}
