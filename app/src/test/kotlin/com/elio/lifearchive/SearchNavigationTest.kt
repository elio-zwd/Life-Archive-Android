package com.elio.lifearchive

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.NoteResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifeArchiveApplication::class, qualifiers = "w432dp-h960dp-mdpi")
class SearchNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun reader(view: View): WebView? = if (view is WebView) view else (view as? ViewGroup)?.let { group ->
        (0 until group.childCount).firstNotNullOfOrNull { reader(group.getChildAt(it)) }
    }

    @Test fun searchResultPassesOriginalBodyOffsetThroughNavigationToWebReaderAndReadingHistory() {
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("note-search")).fetchSemanticsNodes().isNotEmpty() }
        val raw = "\uFEFF---\r\ntitle: 标题\r\n---\r\n# 首标题\r\n" + "🧭İ前文".repeat(80) + " **MixedCase** 后文"
        val expected = raw.indexOf("MixedCase")
        val note = runBlocking {
            (compose.activity.notes.create("文件名.md", RawDocument(raw)) as NoteResult.Committed).value.also {
                compose.activity.notes.updateReadingOffset(it.summary.id, 12)
            }
        }
        compose.onNodeWithTag("note-search").performTextInput("文件名 mixedcase")
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag("note:${note.summary.id.value}") and hasText("MixedCase", substring = true) and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("note:${note.summary.id.value}").assertTextContains("MixedCase", substring = true).performClick()
        compose.waitUntil(15_000) {
            reader(compose.activity.window.decorView)?.let { shadowOf(it).lastLoadedUrl?.contains("offset=") } == true
        }
        val url = shadowOf(requireNotNull(reader(compose.activity.window.decorView))).lastLoadedUrl
        assertEquals(expected.toString(), Uri.parse(url).getQueryParameter("offset"))
        assertEquals(raw, runBlocking { (compose.activity.notes.read(note.summary.id) as NoteResult.Success).value.document.text })
        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("note-search")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(expected, runBlocking { (compose.activity.notes.readReadingOffset(note.summary.id) as NoteResult.Success).value })
    }
}
