package com.elio.lifearchive.data.notes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.elio.lifearchive.core.backup.StorageGate
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NotesStorageTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun open(root: File) = NotesStorage.open(context, root, StorageGate())
    private fun created(result: NoteResult<NoteSnapshot>) = (result as NoteResult.Committed).value
    private class Crash : Error()

    @Test fun managedCreateRecoversTheSameIdentityAfterACommitReceiptIsLost() = runBlocking {
        val root = temp.newFolder()
        val id = NoteId(UUID.randomUUID().toString())
        val original = RawDocument("---\ntitle: 回复标题\n---\n\n原始回复")
        val path = "学习研究/个人笔记/另存的文件.md"
        open(root).use { storage ->
            val repo = storage.repository
            assertTrue(repo.initialize() is NoteResult.Success)
            storage.fault = { if (it == "file") throw IOException("回执丢失") }
            val result = repo.createManagedOnce(id, path, original, repo.knowledgeEpoch)
            assertTrue(result is NoteResult.StorageFailure && result.recoveryRequired)
        }
        open(root).use { storage ->
            val repo = storage.repository
            val epoch = repo.knowledgeEpoch
            val outcomes = List(2) { async {
                repo.createManagedOnce(id, "生活事务/个人笔记/重试名称.md", RawDocument("不能覆盖已保存的回复"), epoch)
            } }.awaitAll()
            assertEquals(List(2) { NoteResult.Success(id) }, outcomes)
            val note = (repo.read(id) as NoteResult.Success).value
            assertEquals(path, note.summary.path.value)
            assertTrue(note.document.text.endsWith("原始回复"))
            assertEquals(id.value, com.elio.lifearchive.core.document.NoteIdentity.read(note.document.text))
            assertNotNull(com.elio.lifearchive.core.document.NoteTimes.read(note.document.text).created)
            val other = NoteId(UUID.randomUUID().toString())
            assertEquals(NoteResult.PathConflict, repo.createManagedOnce(other, path, original, epoch))
            assertTrue(repo.createManagedOnce(other, "不存在的主题/个人笔记/新名.md", original, epoch) is NoteResult.InvalidPath)
            assertTrue(repo.createManagedOnce(other, path, original, epoch + 1) is NoteResult.StorageFailure)
            assertEquals(listOf(id), repo.observeNotes().first().map { it.id })
        }
    }

    @Test fun shortQuestionsMatchOnlyFullTitlesOrTagLevels() = runBlocking {
        open(temp.newFolder()).use { storage ->
            val repo = storage.repository
            val titled = created(repo.create("记录一.md", RawDocument("# 报销\n\n先准备票据。")))
            val tagged = created(repo.create("记录二.md", RawDocument("---\ntags: [生活/体检]\n---\n带证件。")))
            created(repo.create("记录三.md", RawDocument("---\ntags: [生活/费用报销]\n---\n也提到了报销和体检。")))
            created(repo.create("记录四.md", RawDocument("# 报销指南\n\n这里只是一个长标题。")))
            created(repo.create("记录五.md", RawDocument("# 资料\n\n这是一个泛称。")))
            suspend fun hits(question: String) = (storage.library.searchKnowledge(
                KnowledgeQuery(question, mode = KnowledgeSearchMode.QUESTION)) as NoteResult.Success).value.hits.map { it.note.id }

            assertEquals(listOf(titled.summary.id), hits("请问怎么报销？"))
            assertEquals(listOf(tagged.summary.id), hits("体检要带什么？"))
            assertTrue(hits("资料在哪里？").isEmpty())
            assertTrue(hits("签证怎么办？").isEmpty())

            val annual = List(6) { index -> created(repo.create("体检记录-$index.md",
                RawDocument("---\ntags: [生活/体检]\n---\n历次资料。"))).summary.id }
            val ranked = hits("体检怎么办？")
            assertEquals(5, ranked.size)
            assertTrue(ranked.all { it == tagged.summary.id || it in annual })
        }
    }

    @Test fun lifeKnowledgeSearchRanksAndFiltersSavedNotesWhilePreservingSourceOffsets() = runBlocking {
        open(temp.newFolder()).use { storage ->
            val repo = storage.repository
            val source = RawDocument("\uFEFF---\r\ntags: [学习/工具/复习]\r\n未知: 属性专用值\r\n---\r\n# 复习方法\r\n\r\n准确命中的正文。\r\n![[私有图片.png]]")
            val note = created(repo.create("学习研究/个人笔记/方法.md", source))
            val match = created(repo.create("学习研究/视频摘记/例子.md", RawDocument("这里提到复习方法。")))
            repo.writeDraft(Draft(match.summary.id, match.summary.version, 1, RawDocument("仅草稿词")))
            fun NoteResult<KnowledgeListing>.listing() = (this as NoteResult.Success).value
            val all = storage.library.searchKnowledge(KnowledgeQuery("复习方法")).listing()
            assertEquals(listOf(note.summary.id, match.summary.id), all.hits.map { it.note.id })
            assertTrue("学习/工具" in all.tags)

            val query = KnowledgeQuery("准确命中", "学习研究", NoteKind.PERSONAL, "学习/工具")
            val filtered = storage.library.searchKnowledge(query).listing().hits.single()
            assertEquals(source.text.indexOf("准确命中"), filtered.offset)
            assertTrue(filtered.excerpt.contains("准确命中的正文"))
            assertFalse(filtered.excerpt.contains("属性专用值"))
            assertFalse(filtered.excerpt.contains("私有图片.png"))
            for (word in listOf("属性专用值", "私有图片", "仅草稿词", "无匹配")) {
                assertTrue(storage.library.searchKnowledge(KnowledgeQuery(word)).listing().hits.isEmpty())
            }
            assertEquals(source, (repo.read(note.summary.id) as NoteResult.Success).value.document)

            storage.library.trash(note.summary.id, note.summary.version)
            assertTrue(storage.library.searchKnowledge(query).listing().hits.isEmpty())
            storage.library.restore(note.summary.id)
            assertEquals(note.summary.id, storage.library.searchKnowledge(query).listing().hits.single().note.id)

            storage.fault = { if (it == "index") throw IOException("索引暂时不可用") }
            created(repo.create("新笔记.md", RawDocument("唯一待更新关键词")))
            val pending = storage.library.searchKnowledge(KnowledgeQuery("唯一待更新关键词")).listing()
            assertEquals(1, pending.pendingIndex)
            assertTrue(pending.hits.isEmpty())
            storage.fault = {}
            repo.rebuildIndex()
            assertEquals(1, storage.library.searchKnowledge(KnowledgeQuery("唯一待更新关键词")).listing().hits.size)
        }
    }

    @Test fun realFilesPreserveContentAcrossReopenAndRejectStaleSave() = runBlocking {
        val root = temp.newFolder()
        val original = RawDocument("\uFEFF---\r\nunknown: 原文\r\n---\r\n# 中文\n![[file.pdf]]")
        val first = open(root).use { storage ->
            val note = created(storage.repository.create("日记/记录.md", original))
            assertArrayEquals(original.utf8(), File(root, "documents/日记/记录.md").readBytes())
            note
        }
        open(root).use { storage ->
            val repo = storage.repository
            assertEquals(original, (repo.read(first.summary.id) as NoteResult.Success).value.document)
            val outcomes = listOf("甲", "乙").map { text -> async { repo.save(first.summary.id, first.summary.version, RawDocument(text)) } }.awaitAll()
            assertEquals(1, outcomes.count { it is NoteResult.Committed })
            assertEquals(1, outcomes.count { it is NoteResult.Conflict })
            assertEquals(first.summary.id, repo.observeNotes().first().single().id)
        }
    }

    @Test fun newDraftSurvivesOlderAcknowledgementAndWriteFailure() = runBlocking {
        open(temp.newFolder()).use { storage ->
            val repo = storage.repository
            val note = created(repo.create("草稿.md", RawDocument("old")))
            val id = note.summary.id
            val version = note.summary.version
            repo.writeDraft(Draft(id, version, 1, RawDocument("first")))
            repo.writeDraft(Draft(id, version, 2, RawDocument("second")))
            val saved = created(repo.save(id, version, RawDocument("first"), 1))
            assertEquals(2L, (repo.readDraft(id) as NoteResult.Success).value!!.revision)
            storage.fault = { if (it == "write") throw IOException("磁盘已满") }
            assertTrue(repo.save(id, saved.summary.version, RawDocument("second"), 2) is NoteResult.StorageFailure)
            assertEquals("first", (repo.read(id) as NoteResult.Success).value.document.text)
            assertEquals("second", (repo.readDraft(id) as NoteResult.Success).value!!.document.text)
            storage.fault = {}
            repo.save(id, saved.summary.version, RawDocument("second"), 2)
            assertNull((repo.readDraft(id) as NoteResult.Success).value)
        }
    }

    @Test fun journalRecoversBeforeAndAfterFileReplacement() = runBlocking {
        for (point in listOf("journal", "file")) {
            val root = temp.newFolder()
            val note = open(root).use { storage ->
                val original = created(storage.repository.create("中断.md", RawDocument("old")))
                storage.fault = { if (it == point) throw Crash() }
                try { storage.repository.save(original.summary.id, original.summary.version, RawDocument("new")); fail("应中断") } catch (_: Crash) { }
                original
            }
            open(root).use { storage ->
                val recovered = (storage.repository.read(note.summary.id) as NoteResult.Success).value
                assertEquals("new", recovered.document.text)
                assertNotEquals(note.summary.version, recovered.summary.version)
                assertFalse(File(root, "operations/save.json").exists())
            }
        }
    }

    @Test fun indexFailureDoesNotLoseCommittedBodyOrIdentity() = runBlocking {
        open(temp.newFolder()).use { storage ->
            storage.fault = { if (it == "index") throw IOException("索引故障") }
            val result = storage.repository.create("搜索.md", RawDocument("中文 searchable")) as NoteResult.Committed
            assertTrue(result.indexPending)
            assertEquals("中文 searchable", (storage.repository.read(result.value.summary.id) as NoteResult.Success).value.document.text)
            storage.fault = {}
            assertTrue(storage.repository.rebuildIndex() is NoteResult.Success)
            assertEquals(result.value.summary.id, storage.repository.observeNotes().first().single().id)
            assertFalse(storage.repository.observeNotes().first().single().indexPending)
        }
    }

    @Test fun pathValidationAndAttachmentReopen() = runBlocking {
        val root = temp.newFolder()
        val bytes = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val path = open(root).use { storage ->
            val repo = storage.repository
            assertTrue(repo.create("../bad.md", RawDocument("")) is NoteResult.InvalidPath)
            assertTrue(repo.create("CON.md", RawDocument("")) is NoteResult.InvalidPath)
            repo.create("中文.md", RawDocument(""))
            assertTrue(repo.create("中文.md", RawDocument("different")) is NoteResult.PathConflict)
            repo.create("Test.md", RawDocument(""))
            assertTrue(repo.create("test.md", RawDocument("")) is NoteResult.PathConflict)
            (repo.importAttachment("图片/原图.bin", ByteArrayInputStream(bytes)) as NoteResult.Success).value
        }
        open(root).use { storage ->
            val output = ByteArrayOutputStream()
            assertTrue(storage.repository.copyAttachment(path, output) is NoteResult.Success)
            assertArrayEquals(bytes, output.toByteArray())
        }
    }

    @Test fun readingOffsetSurvivesReopenWithoutChangingBodyOrVersion() = runBlocking {
        val root = temp.newFolder()
        val note = open(root).use { storage ->
            val note = created(storage.repository.create("阅读位置.md", RawDocument("# 原文\n段落")))
            assertTrue(storage.repository.updateReadingOffset(note.summary.id, 5) is NoteResult.Success)
            assertTrue(storage.repository.updateReadingOffset(note.summary.id, -1) is NoteResult.InvalidPosition)
            note
        }
        open(root).use { storage ->
            assertEquals(5, (storage.repository.readReadingOffset(note.summary.id) as NoteResult.Success).value)
            assertEquals(note, (storage.repository.read(note.summary.id) as NoteResult.Success).value)
        }
    }

    @Test fun damagedIndexIsRebuiltWithoutResettingState() = runBlocking {
        val root = temp.newFolder()
        val note = open(root).use { created(it.repository.create("保留ID.md", RawDocument("正文"))) }
        File(root, "index.db").writeText("故意破坏派生索引")
        open(root).use { storage ->
            assertTrue(storage.repository.rebuildIndex() is NoteResult.Success)
            assertEquals(note.summary.id, storage.repository.observeNotes().first().single().id)
            assertEquals("正文", (storage.repository.read(note.summary.id) as NoteResult.Success).value.document.text)
        }
    }

    @Test fun damagedStateIsNotSilentlyDeletedAndRecreated() = runBlocking {
        val root = temp.newFolder()
        open(root).use { created(it.repository.create("不能丢ID.md", RawDocument("原文"))) }
        val stateFile = File(root, "state.db")
        val damaged = "损坏状态库，不能删库冒充成功".toByteArray()
        stateFile.writeBytes(damaged)
        open(root).use { storage ->
            assertTrue(storage.repository.initialize() is NoteResult.StorageFailure)
            assertArrayEquals(damaged, stateFile.readBytes())
            assertEquals("原文", File(root, "documents/不能丢ID.md").readText())
        }
    }

    @Test fun fiveHundredNotesAndOneMiBRemainReadable() = runBlocking {
        val root = temp.newFolder()
        open(root).use { storage ->
            repeat(500) { i ->
                val text = if (i == 499) "x".repeat(1024 * 1024) + "\n\n末段标记" else "中英 sample $i\n".repeat(600)
                val note = created(storage.repository.create("本子/笔记$i.md", RawDocument(text)))
                assertEquals(text, (storage.repository.read(note.summary.id) as NoteResult.Success).value.document.text)
            }
            assertEquals(500, storage.repository.observeNotes().first().size)
            assertEquals(499, (storage.library.query(NotesQuery(text = "中英")) as NoteResult.Success).value.notes.size)
            val listed = (storage.library.searchKnowledge(KnowledgeQuery("中英")) as NoteResult.Success).value
            assertEquals(499, listed.total)
            assertEquals(50, listed.hits.size)
            val longHit = (storage.library.searchKnowledge(KnowledgeQuery("末段标记")) as NoteResult.Success).value.hits.single()
            assertEquals(1024 * 1024 + 2, longHit.offset)
            assertTrue(longHit.excerpt.contains("末段标记"))
            val times = (0 until 20).map { val start = System.nanoTime(); assertEquals(1, (storage.library.query(NotesQuery(text = "sample 123")) as NoteResult.Success).value.notes.size); (System.nanoTime() - start) / 1_000_000 }
            println("电脑热搜索 20 次 p95=${times.sorted()[18]} ms；不代表目标机性能")
        }
        open(root).use { assertEquals(500, it.repository.observeNotes().first().size) }
    }

    @Test fun questionSearchRanksThirtyChineseQuestionsAndRejectsWeakEvidence() = runBlocking {
        val questions = listOf(
            "访客网络隔离" to "家里有客人，访客网络隔离要怎么打开？",
            "高铁改签手续费" to "高铁改签手续费是多少来着？",
            "烘焙面团回温" to "从冰箱拿出来以后，烘焙面团回温要等多久？",
            "跑步心率区间" to "我上次记过跑步心率区间，找得到吗？",
            "家庭相册备份" to "请问家庭相册备份上次存到哪里了？",
            "空气滤芯更换" to "有没有记录空气滤芯更换的顺序？",
            "蓝牙键盘配对" to "蓝牙键盘配对怎么重新开始？",
            "护照照片规格" to "办理护照要准备哪种照片规格？",
            "阳台番茄授粉" to "阳台番茄授粉失败时我写了哪些处理办法？",
            "长途行李清单" to "帮我查一下长途行李清单里漏过什么。",
            "体检预约流程" to "我想知道体检预约流程的第一步。",
            "家庭用电账单" to "上个月家庭用电账单哪个项目变化了？",
            "移动硬盘加密" to "移动硬盘加密之后应该怎样验证？",
            "离线地图下载" to "没有网络时，离线地图下载用的是哪个菜单？",
            "出租屋水表读数" to "能告诉我出租屋水表读数的记录方法吗？",
            "晨间拉伸顺序" to "在家练习，晨间拉伸顺序是什么？",
            "车辆保养周期" to "请帮我翻出车辆保养周期那条笔记。",
            "旧家具回收预约" to "有没有旧家具回收预约的电话号码？",
            "客厅灯光布置" to "客厅灯光布置有哪些选项？",
            "夏季空调清洁" to "夏季空调清洁应该每年做几次？",
            "课程录屏权限" to "录屏权限忘了开，上课前要怎么检查？",
            "银行转账限额" to "昨天调整的银行转账限额是多少？",
            "自行车补胎工具" to "自行车补胎工具该带哪几件？",
            "小区访客登记" to "等会带朋友回小区，访客登记在哪里办？",
            "纸质发票归档" to "纸质发票要怎么归档，有口诀吗？",
            "Markdown相对路径" to "笔记迁移用到的 markdown 相对路径，之前是怎么处理的？",
            "咖啡研磨刻度" to "手冲过酸，咖啡研磨刻度当时写的是几格？",
            "相机白平衡偏移" to "室内拍照偏黄，白平衡偏移写在相机哪页？",
            "显示器色彩校准" to "想了解一下显示器色彩校准，有自己的记录吗？",
            "手写笔电量提示" to "手写笔电量提示为什么没有了？",
        )
        open(temp.newFolder()).use { storage ->
            val repo = storage.repository
            val ids = questions.mapIndexed { index, (term, _) ->
                val text = when (index % 3) {
                    0 -> "# $term\n\n步骤记录在这一段。"
                    1 -> "---\ntags: [归档/$term]\n---\n\n这里记录实测结果。"
                    else -> "# 日常记录\n\n已验证$term，补充说明见本段。"
                }
                created(repo.create("验收/个人笔记/资料-$index.md", RawDocument(text))).summary.id
            }
            repeat(500 - ids.size) { index ->
                val text = when (index) {
                    0 -> "a".repeat(50 * 1024) + "\n\n这是一篇长资料。"
                    1 -> "x".repeat(1024 * 1024) + "\n\n山间测绘坐标收录在这里。"
                    else -> "# 旧记录\n\n时间安排：有关${questions[index % questions.size].first.dropLast(2)}的背景。"
                }
                created(repo.create("验收/个人笔记/旧记录-$index.md", RawDocument(text)))
            }
            val source = created(repo.create("临时记录.md", RawDocument("---\nother: 星期四谱仪调度\n---\n\n![[南岸测量航标.png]]")))
            repo.writeDraft(Draft(source.summary.id, source.summary.version, 1, RawDocument("独有未发草稿内容")))
            val trashed = created(repo.create("准备移除.md", RawDocument("极地风速校准手册")))
            storage.library.trash(trashed.summary.id, trashed.summary.version)
            suspend fun listing(text: String) = (storage.library.searchKnowledge(
                KnowledgeQuery(text, mode = KnowledgeSearchMode.QUESTION)) as NoteResult.Success).value
            suspend fun find(text: String) = listing(text).hits

            find(questions.first().second)
            var matched = 0
            val times = questions.mapIndexed { index, (_, question) ->
                val start = System.nanoTime()
                val hits = find(question)
                val elapsed = (System.nanoTime() - start) / 1_000_000
                assertTrue(hits.size <= 5)
                assertEquals(hits.size, hits.map { it.note.id }.distinct().size)
                if (hits.any { it.note.id == ids[index] }) matched++
                elapsed
            }
            assertTrue("前五条命中 $matched/30", matched >= 24)
            println("自动找 Life 资料：前五条命中 $matched/30，电脑热检索 p95=${times.sorted()[28]} ms")
            val longHit = find("请问山间测绘坐标怎么写？").single()
            assertEquals(1024 * 1024 + 2, longHit.offset)
            for (question in listOf("", "可以告诉我吗？", "如何改签？", "星期四谱仪调度在哪里？", "南岸测量航标怎么摆？",
                "有独有未发草稿内容吗？", "极地风速校准手册是什么？", "深海珊瑚采样要多久？", "请问时间安排是什么？")) {
                assertTrue("不应推荐：$question", find(question).isEmpty())
            }
            storage.fault = { if (it == "index") throw IOException("索引暂时不可用") }
            created(repo.create("台风模型数据.md", RawDocument("台风模型数据的实测值。")))
            val pending = listing("台风模型数据在哪里？")
            assertEquals(1, pending.pendingIndex)
            assertTrue(pending.hits.isEmpty())
        }
    }
}
