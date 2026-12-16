package com.elio.lifearchive

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.elio.jianyu.data.ChatDao
import com.elio.jianyu.domain.Message
import com.elio.jianyu.ui.AppTestTags
import com.elio.jianyu.ui.navigation.AppDestination
import com.elio.lifearchive.core.designsystem.colors
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.core.document.documentDigest
import com.elio.lifearchive.core.markdown.MarkdownSelection
import com.elio.lifearchive.domain.notes.NoteResult
import com.elio.jianyu.domain.LifeKnowledgeQuery
import com.elio.jianyu.domain.LifeKnowledgeResult
import com.elio.jianyu.domain.OpenLifeNote
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LifeArchiveApplication::class)
class BusinessHostUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @After fun closeRuntime() {
        val context = compose.activity.applicationContext
        compose.activityRule.scenario.close()
        resetJianyuRuntimeForTest(context)
    }

    @Test fun realEntryAndUnsentInputSurviveSwitchingAndActivityRecreation() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        assertFalse("Life 冷启动不能打开见域数据库", compose.activity.getDatabasePath("jianyu_roundtable_database").exists())
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("jianyu_app_content_root").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("见域暂时无法打开，请重试。").fetchSemanticsNodes().isNotEmpty()
        }
        val logs = ShadowLog.getLogsForTag("JianyuHost").joinToString("\n") { it.msg }
        check(compose.onAllNodesWithTag("jianyu_app_content_root").fetchSemanticsNodes().isNotEmpty()) { "见域未就绪：$logs" }
        compose.onNodeWithTag("jianyu_app_content_root").assertIsDisplayed()
        compose.onNodeWithTag("chat_input").performTextInput("尚未发送的输入，重建后仍应保留")
        focusWindow()
        switchTo("LIFE")
        compose.onNodeWithTag("new-note").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat_input").assertTextContains("尚未发送的输入，重建后仍应保留")
    }

    @Test fun lifeKnowledgeOpensSavedNoteThroughTheRealConversationAndReader() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        val result = runBlocking {
            compose.activity.notes.create("学习研究/个人笔记/本地资料验收.md",
                RawDocument("# 合成资料\n\n专用检索短语只出现在保存后的正文。"))
        }
        check(result is NoteResult.Committed)
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat_input").performTextInput("保留这段未发送的输入")
        compose.onNodeWithContentDescription("添加功能").performClick()
        compose.onNodeWithText("选择资料").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Life 笔记").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Life 笔记").performClick()
        compose.onNodeWithText("搜索标题或正文").performTextInput("专用检索短语")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("合成资料").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("合成资料").performClick()
        compose.onNodeWithText("打开 Life 原文").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("本地资料验收").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("本地资料验收").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        focusWindow()
        switchTo("JIANYU")
        compose.onNodeWithTag("chat_input").assertTextContains("保留这段未发送的输入", substring = true)
    }

    @Test fun lifePreview() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        val result = runBlocking {
            compose.activity.notes.create("学习研究/个人笔记/片段验收.md",
                RawDocument("---\r\nunknown: 不发送的属性\r\n---\r\n# 合成片段\r\n\r\n选取这段资料正文。 ![[不要传输附件.png]]"))
        }
        check(result is NoteResult.Committed)
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat_input").performTextInput("只问本轮的问题")
        compose.onNodeWithContentDescription("添加功能").performClick()
        compose.onNodeWithText("选择资料").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Life 笔记").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Life 笔记").performClick()
        compose.onNodeWithText("搜索标题或正文").performTextInput("选取这段资料")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("合成片段").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("合成片段").performClick()
        compose.onNodeWithText("选入本轮").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("完成选择").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("完成选择").performClick()
        compose.onNodeWithContentDescription("发送").performClick()
        compose.onNodeWithText("确认发送 Life 资料").assertIsDisplayed()
        compose.onNodeWithText("模型 · Gemini", substring = true).assertIsDisplayed()
        compose.onNodeWithText("选取这段资料正文。").assertIsDisplayed()
        compose.onNodeWithText("不发送的属性", substring = true).assertDoesNotExist()
        compose.onNodeWithText("不要传输附件", substring = true).assertDoesNotExist()
        compose.onNodeWithText("返回").performClick()
        compose.onNodeWithTag("chat_input").assertTextContains("只问本轮的问题", substring = true)
        // 沙箱没有 Key。通过实际发送入口走到独立回合的失败状态，避免依赖真实服务。
        compose.onNodeWithContentDescription("发送").performClick()
        compose.onNodeWithText("确认并发送").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("生成失败").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("dialog_message_list").performScrollToNode(hasText("只问本轮的问题"))
        compose.onNodeWithText("只问本轮的问题").assertIsDisplayed()
    }

    @Test fun automaticLifeSearchRequiresConfirmationAndAllowsOrdinarySend() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            val notes = compose.activity.notes
            check(notes.create("验收/个人笔记/网络设置.md", RawDocument(
                "---\nunknown: 不发送的属性\n---\n# 访客网络隔离\n\n打开隔离开关。 ![[不要发送的附件.png]]",
            )) is NoteResult.Committed)
            check(notes.create("验收/个人笔记/补充资料.md", RawDocument("# 演示增选资料\n\n手动加入的补充说明。")) is NoteResult.Committed)
        }
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("添加功能").performClick()
        compose.onNodeWithText("选择资料").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("自动找 Life 资料").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("自动找 Life 资料").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("取消").performClick()

        val input = compose.onNodeWithTag("chat_input")
        val question = "家里访客网络隔离怎么开启？"
        fun preview(text: String) {
            input.performTextReplacement(text)
            compose.onNodeWithContentDescription("发送").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("确认发送 Life 资料").fetchSemanticsNodes().isNotEmpty() }
        }

        preview(question)
        compose.onNodeWithText("模型 · Gemini", substring = true).assertIsDisplayed()
        compose.onNodeWithText("打开隔离开关。").assertIsDisplayed()
        compose.onNodeWithText("不发送的属性", substring = true).assertDoesNotExist()
        compose.onNodeWithText("不要发送的附件", substring = true).assertDoesNotExist()
        compose.onNodeWithText("移除此片段").performScrollTo().performClick()
        compose.onNodeWithText("确认并发送").assertDoesNotExist()
        compose.onNodeWithText("返回").performClick()
        input.assertTextContains(question, substring = true)

        val noAnswer = "火星轨道交会校准在哪里？"
        preview(noAnswer)
        compose.onNodeWithText("没有找到可自动引用的 Life 片段。").assertIsDisplayed()
        compose.onNodeWithText("改为普通发送").performScrollTo().performClick()
        compose.waitUntil(10_000) { ShadowToast.getTextOfLatestToast()?.contains("没有可用的 API 密钥") == true }
        compose.onNodeWithText("返回").performClick()
        input.assertTextContains(noAnswer, substring = true)

        preview(question)
        compose.onNodeWithText("增选 Life 片段").performScrollTo().performClick()
        compose.onNodeWithText("搜索标题或正文").performTextInput("手动加入的补充说明")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("演示增选资料").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("演示增选资料").performClick()
        compose.onNodeWithText("选入本轮").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("完成选择").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("完成选择").performClick()
        compose.onNodeWithText("手动加入的补充说明。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("确认并发送").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("生成失败").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("dialog_message_list").performScrollToNode(hasText(question))
        compose.onNodeWithText(question).assertIsDisplayed()
    }

    @Test fun lifeCitation() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        val notes = compose.activity.notes
        val library = compose.activity.library
        val backup = compose.activity.backup
        runBlocking {
            val raw = "# 合成引用\n\n独有的原文片段。"
            val note = (notes.create("引用测试.md", RawDocument(raw)) as NoteResult.Committed).value
            val opened = mutableListOf<NoteDestination>()
            val adapter = LifeKnowledgeAdapter(library, notes) { opened.add(it) }
            val hit = (adapter.search(LifeKnowledgeQuery("独有的原文")) as LifeKnowledgeResult.Found).hits.single()
            val preview = checkNotNull(adapter.excerpt(hit))
            assertTrue(adapter.validate(listOf(preview)))
            val savedBackup = ByteArrayOutputStream()
            backup.export(savedBackup)
            backup.commit(backup.prepare(savedBackup.toByteArray().inputStream()))
            assertFalse("相同版本的笔记库恢复后也要重新确认", adapter.validate(listOf(preview)))
            val afterRestore = checkNotNull(adapter.excerpt(hit))
            assertTrue(adapter.validate(listOf(afterRestore)))
            val movedRaw = "# 新增段落\n\n本段用于改变位置。\n\n" + raw
            val moved = (notes.save(note.summary.id, note.summary.version, RawDocument(movedRaw)) as NoteResult.Committed).value
            assertFalse(adapter.validate(listOf(afterRestore)))
            assertTrue(adapter.open(preview.citation) == OpenLifeNote.OPENED)
            val navigation = opened.single()
            assertTrue(navigation.id == note.summary.id.value)
            assertTrue(navigation.offset == movedRaw.indexOf("独有的原文片段"))
            assertTrue(navigation.expectedVersion == moved.summary.version.value)
            library.trash(moved.summary.id, moved.summary.version)
            assertTrue(adapter.open(preview.citation) == OpenLifeNote.MISSING)
        }
    }

    @Test fun lifeReaderAsksJianyuWithoutReplacingTheDraftOrReader() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        val host = ViewModelProvider(compose.activity)[BusinessHostViewModel::class.java]
        val note = runBlocking {
            (compose.activity.notes.create("学习研究/个人笔记/阅读提问验收.md", RawDocument(
                "# 阅读资料\n\n正文是本次手动带入的资料。 ![[排除的附件.png]]",
            )) as NoteResult.Committed).value
        }
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        val input = compose.onNodeWithTag("chat_input")
        input.performTextInput("之前在见域写的草稿")
        val mine = compose.onNodeWithTag(AppTestTags.destination(AppDestination.MINE))
        mine.performClick().assertIsSelected()
        compose.runOnIdle { host.openLifeNote(NoteDestination(note.summary.id.value)) }
        fun startFromReader() {
            compose.waitUntil(15_000) { compose.onAllNodesWithText("阅读提问验收").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("更多").performClick()
            compose.onNodeWithText("用见域提问").performClick()
            try {
                compose.waitUntil(10_000) { compose.onAllNodesWithText("正文是本次手动带入的资料。").fetchSemanticsNodes().isNotEmpty() }
            } catch (failure: ComposeTimeoutException) {
                val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes().map { it.config[SemanticsProperties.Text] }.distinct()
                throw AssertionError("阅读提问未到达预览。业务=${host.selected.value}，待处理=${host.readingReference.value != null}，显示=$texts", failure)
            }
        }
        startFromReader()
        compose.onNodeWithText("排除的附件", substring = true).assertDoesNotExist()
        compose.onNodeWithText("返回 Life").performClick()
        startFromReader()
        compose.onNodeWithText("选入本轮").performClick()
        input.assertTextContains("之前在见域写的草稿", substring = true)
        compose.onNodeWithContentDescription("发送").performClick()
        compose.onNodeWithText("确认发送 Life 资料").assertIsDisplayed()
        compose.onNodeWithText("正文是本次手动带入的资料。").assertIsDisplayed()
        compose.onNodeWithText("返回").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        mine.assertIsSelected()
    }

    @Test fun lifeReaderSelectionRequiresAUniqueCurrentSavedSourceRange() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        val notes = compose.activity.notes
        val adapter = LifeKnowledgeAdapter(compose.activity.library, notes) {}
        runBlocking {
            val raw = "---\ntitle: 合成笔记\n---\n\n前缀 **精确选择**一段，后缀不应带入。\n\n不应匹配，不应匹配。"
            val note = (notes.create("选区验收.md", RawDocument(raw)) as NoteResult.Committed).value
            val id = note.summary.id
            val start = raw.indexOf("前缀")
            val end = raw.indexOf("\n\n不应")
            val selection = MarkdownSelection("精确选择一段", start, end)
            val reference = checkNotNull(adapter.prepareReading(id, documentDigest(raw), selection))
            val excerpt = checkNotNull(adapter.readReference(reference))
            assertTrue(excerpt.text == "精确选择一段")
            assertTrue(adapter.validate(listOf(excerpt)))
            assertTrue(adapter.prepareReading(id, documentDigest(raw), MarkdownSelection("不应匹配", end + 2, raw.length)) == null)
            assertTrue(adapter.prepareReading(id, documentDigest(raw), MarkdownSelection("合成笔记", 0, start)) == null)
            assertTrue(adapter.prepareReading(id, documentDigest(raw + "未保存"), selection) == null)
            check(notes.save(id, note.summary.version, RawDocument(raw + "\n\n另一段")) is NoteResult.Committed)
            assertTrue(adapter.readReference(reference) == null)
        }
    }

    @Test fun lifeReplySaveUsesTheEditablePreviewAndReusesTheFirstNote() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        val host = ViewModelProvider(compose.activity)[BusinessHostViewModel::class.java]
        focusWindow()
        switchTo("JIANYU")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        val conversation = (host.jianyu.value as JianyuHostState.Ready).session.conversation
        compose.runOnIdle { conversation.ensureConversationReady() }
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() && conversation.currentSessionId.value != null
        }
        val notes = compose.activity.notes
        val context = compose.activity.applicationContext
        val replyId = runBlocking(Dispatchers.IO) {
            // 测试向已经初始化的见域库注入完成回复，生产宿主仍只使用公开会话接口。
            val database = Class.forName("com.elio.jianyu.data.RoundtableDatabase")
            val provider = database.getField("Companion").get(null)
            val active = provider.javaClass.getMethod("getDatabase", android.content.Context::class.java, CoroutineScope::class.java)
                .invoke(provider, context, this)
            val dao = database.getMethod("chatDao").invoke(active) as ChatDao
            val session = requireNotNull(conversation.currentSessionId.value)
            val question = dao.insertMessage(Message(chatId = session, senderId = "user", senderName = "你", avatar = "", text = "合成问题"))
            dao.insertMessage(Message(chatId = session, senderId = "life-note-fixture-role",
                senderName = "验收角色", avatar = "", text = "这是可保存的合成回复。", questionMessageId = question))
        }
        val moreTag = "answer_more_$replyId"
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(moreTag).fetchSemanticsNodes().isNotEmpty() }
        fun openSave() {
            compose.onNodeWithTag("dialog_message_list").performScrollToNode(hasTestTag(moreTag))
            compose.onNodeWithTag(moreTag).performClick()
            compose.onNodeWithText("保存为 Life 笔记").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("待整理").fetchSemanticsNodes().isNotEmpty() }
        }
        openSave()
        compose.onNodeWithText("取消").performClick()
        assertTrue(runBlocking { notes.observeNotes().first().isEmpty() })

        openSave()
        compose.onNodeWithTag("life_note_title").performScrollTo().performTextReplacement("自己填写的标题")
        compose.onNodeWithTag("life_note_filename").performScrollTo().performTextReplacement("不同的文件名")
        compose.onNodeWithText("待整理").performScrollTo().performClick()
        compose.onNodeWithText("学习研究").performClick()
        compose.onNodeWithTag("life_note_body").performScrollTo().performTextReplacement("编辑后的回复正文")
        fun save() {
            compose.onNodeWithText("确认保存").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("已保存到 Life").fetchSemanticsNodes().isNotEmpty() }
        }
        save()
        compose.onNodeWithText("完成").performClick()
        openSave()
        save()
        runBlocking {
            val saved = notes.observeNotes().first().single()
            assertTrue(saved.path.value == "学习研究/个人笔记/不同的文件名.md")
            val document = (notes.read(saved.id) as NoteResult.Success).value.document.text
            assertTrue(DocumentAnalyzer.analyze(document).title == "自己填写的标题")
            assertTrue(document.endsWith("编辑后的回复正文"))
        }
    }

    private fun focusWindow() {
        compose.runOnIdle { compose.activity.window.decorView.dispatchWindowFocusChanged(true) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("business-switch").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun switchTo(name: String) {
        compose.onNodeWithTag("business-switch").assertContentDescriptionEquals("切换业务").performClick()
        compose.onNodeWithTag("business-select-$name").performClick()
    }

    @Test fun switchMenuSurvivesFocusTransferToPopupAndAllowsSelection() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow()
        compose.onNodeWithTag("business-switch").performClick()
        // 真机的可聚焦 Popup 会让 Activity 窗口失焦；Robolectric 需显式发送该事件。
        compose.runOnIdle { compose.activity.window.decorView.dispatchWindowFocusChanged(false) }
        compose.mainClock.advanceTimeBy(3_000)
        compose.onNodeWithTag("business-select-LIFE").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("business-select-JIANYU").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("business-select-PET").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("business-select-JIANYU").performClick()
        compose.onNodeWithTag("business-select-PET").assertDoesNotExist()
        compose.runOnIdle { compose.activity.window.decorView.dispatchWindowFocusChanged(true) }
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat_input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat_input").assertIsDisplayed()
        // 菜单关闭后仍保留原有规则：其他窗口取得焦点时隐藏悬浮入口。
        compose.runOnIdle { compose.activity.window.decorView.dispatchWindowFocusChanged(false) }
        compose.onNodeWithTag("business-switch").assertDoesNotExist()
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun petDraftAndMemorySurviveThreeDomainSwitchAndRecreation() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        assertFalse("Life 冷启动不能打开宠物库", compose.activity.getDatabasePath("companion.db").exists())
        focusWindow(); switchTo("PET")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("pet-input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-input").performTextInput("给伙伴的未发送输入")
        compose.onNodeWithTag("pet-input").assertIsDisplayed()
        compose.onNodeWithTag("pet-send").assertIsDisplayed()
        captureCompanion("conversation")
        compose.onNodeWithText("记忆", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("pet-memory-add").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("希望伙伴记住的事").performTextInput("合成资料：周末喜欢散步")
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("pet-memory-text").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-memory-text").assertTextContains("合成资料：周末喜欢散步")
        compose.onNodeWithText("保存").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("合成资料：周末喜欢散步").fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("LIFE")
        compose.activityRule.scenario.recreate()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("PET")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("pet-root").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("陪伴", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("pet-input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-input").assertTextContains("给伙伴的未发送输入")
        compose.onNodeWithText("记忆", useUnmergedTree = true).performClick()
        compose.onNodeWithText("合成资料：周末喜欢散步").performScrollTo().assertIsDisplayed()
        val repository = compose.activity.companionProvider.get()
        val memoryId = repository.state.value.memories.single().id
        captureCompanion("memories")
        compose.onNodeWithTag("pet-memory-edit-$memoryId").performScrollTo().performClick()
        compose.onNodeWithText("希望伙伴记住的事").performTextClearance()
        compose.onNodeWithText("希望伙伴记住的事").performTextInput("更正后：周末喜欢在公园散步")
        compose.onNodeWithText("保存").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("更正后：周末喜欢在公园散步").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-memory-delete-$memoryId").performScrollTo().performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("更正后：周末喜欢在公园散步").assertIsDisplayed()
        compose.onNodeWithTag("pet-memory-delete-$memoryId").performClick()
        compose.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("更正后：周末喜欢在公园散步").fetchSemanticsNodes().isEmpty() }
        assertTrue(repository.state.value.memories.none { it.id == memoryId })
    }

    @Test
    @Config(sdk = [34], application = LifeArchiveApplication::class, qualifiers = "w432dp-h960dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun memoryNotebookUsesTheSharedThemes() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("PET")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("pet-input").fetchSemanticsNodes().isNotEmpty() }
        val repository = compose.activity.companionProvider.get()
        runBlocking {
            repository.remember("周末喜欢散步")
            repository.remember("喜欢安静的交流方式")
            repository.remember("忙的时候，希望先听我说完。")
        }
        compose.onNodeWithTag("pet-tab-1").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("忙的时候，希望先听我说完。").fetchSemanticsNodes().isNotEmpty() }
        val app = ViewModelProvider(compose.activity)[AppViewModel::class.java]
        for (theme in com.elio.lifearchive.core.preferences.DocumentTheme.entries) {
            compose.runOnIdle { runBlocking { compose.activity.preferences.setDocumentTheme(theme) } }
            // DataStore 完成写入时，宿主可能尚未收到新值。先等主题到达，再检查实际渲染颜色。
            compose.waitUntil(10_000) {
                compose.runOnIdle { app.state.value.preferences.documentTheme == theme }
            }
            compose.waitForIdle()
            compose.onNodeWithText("共同记忆").assertIsDisplayed()
            compose.onNodeWithTag("pet-memory-portrait").assertIsDisplayed()
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText("共同记忆").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
            org.junit.Assert.assertEquals(com.elio.lifearchive.core.designsystem.DocumentPalette.valueOf(theme.name).colors.ink,
                results.single().layoutInput.style.color)
            captureCompanion("memories-${theme.name.lowercase()}")
            val memoryId = repository.state.value.memories.first().id
            compose.onNodeWithTag("pet-memory-edit-$memoryId").performScrollTo().performClick()
            captureCompanion("memory-sheet-${theme.name.lowercase()}", dialog = true)
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithTag("pet-tab-0").performClick()
            compose.onNodeWithTag("pet-large-avatar").assertIsDisplayed()
            captureCompanion("conversation-${theme.name.lowercase()}")
            compose.onNodeWithTag("pet-tab-2").performClick()
            captureCompanion("settings-${theme.name.lowercase()}")
            compose.onNodeWithTag("pet-profile-edit").performScrollTo().performClick()
            captureCompanion("profile-sheet-${theme.name.lowercase()}", dialog = true)
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithTag("pet-tab-1").performClick()
        }
    }

    private fun captureCompanion(name: String, dialog: Boolean = false) {
        val directory = java.io.File(System.getProperty("java.io.tmpdir"), "life-archive-companion-previews").apply { mkdirs() }
        compose.runOnIdle {
            val view = compose.activity.findViewById<android.view.View>(android.R.id.content)
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            view.draw(canvas)
            if (dialog) org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView.draw(canvas)
            java.io.File(directory, "$name.png").outputStream().use { output -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output) }
            bitmap.recycle()
        }
    }

    @Test fun inAppCompanionCanBeClosedWhilePetPageIsInactive() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("PET")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("pet-input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-tab-2").performClick()
        compose.onNodeWithTag("pet-in-app-visible").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(isToggleable() and isOn()).fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("LIFE")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("in-app-companion").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("in-app-companion-drag").performTouchInput {
            down(center); moveBy(androidx.compose.ui.geometry.Offset(-1000f, -1000f)); up()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("in-app-companion-drag").assertIsDisplayed()
        val bounds = compose.onNodeWithTag("in-app-companion").fetchSemanticsNode().boundsInRoot
        assertTrue("小窗拖动后必须保留可见手柄", bounds.left >= 0f && bounds.top >= 0f)
        compose.onNode(hasText("收起") and hasAnyAncestor(hasTestTag("in-app-companion"))).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("in-app-companion").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("in-app-companion").assertDoesNotExist()
    }

    @Test @Config(sdk = [34], application = LifeArchiveApplication::class, qualifiers = "w432dp-h960dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun inAppDialogueAndPageContinueTheSameDraft() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("PET")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("pet-input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-input").performTextInput("同一份草稿")
        compose.onNodeWithTag("pet-tab-2").performClick()
        compose.onNodeWithTag("pet-in-app-visible").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(isToggleable() and isOn()).fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("LIFE")
        captureCompanion("in-app-idle")
        compose.onNodeWithTag("in-app-companion-chat").performClick()
        compose.onNodeWithTag("in-app-companion-input").performScrollTo().assertTextContains("同一份草稿")
        compose.onNodeWithTag("in-app-companion-input").performTextInput("，在小窗继续")
        captureCompanion("in-app-dialogue")
        compose.onNodeWithText("结束对话").performScrollTo().performClick()
        compose.onNodeWithTag("in-app-companion-dialogue").assertDoesNotExist()
        compose.onNodeWithTag("in-app-companion-chat").performClick()
        compose.onNodeWithText("回到伙伴").performScrollTo().performClick()
        compose.onNodeWithTag("pet-input").assertTextContains("同一份草稿，在小窗继续")
    }

    @Test fun profileSheetRetainsUnsavedTextAcrossActivityRecreation() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("new-note").fetchSemanticsNodes().isNotEmpty() }
        focusWindow(); switchTo("PET")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("pet-input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-tab-2").performClick()
        compose.onNodeWithTag("pet-profile-edit").performScrollTo().performClick()
        compose.onNodeWithTag("pet-profile-name").performTextClearance()
        compose.onNodeWithTag("pet-profile-name").performTextInput("小日和")
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("pet-profile-name").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pet-profile-name").assertTextContains("小日和")
        compose.onNodeWithTag("pet-editor-save").performClick()
        compose.waitUntil(10_000) { compose.activity.companionProvider.get().state.value.profile.name == "小日和" }
        compose.onNodeWithTag("pet-editor-sheet").assertDoesNotExist()
    }
}
