package com.elio.lifearchive

import android.graphics.Rect
import android.view.View
import android.view.WindowManager.LayoutParams
import androidx.test.core.app.ApplicationProvider
import com.elio.lifearchive.core.designsystem.DocumentPalette
import com.elio.lifearchive.core.designsystem.colors
import androidx.compose.ui.graphics.toArgb
import com.elio.lifearchive.domain.pet.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w432dp-h960dp-mdpi")
class CompanionOverlayPanelTest {
    @Test fun sizeMenuRestoresFractionWithoutTreatingInitialProgressAsUserInput() {
        val menus = CompanionOverlayMenus(ApplicationProvider.getApplicationContext(), DocumentPalette.BLUE)
        var saved: Int? = null
        val body = menus.size(
            heightFraction = .32f,
            onTouch = { fail("初始化不应触发拖动") },
            onPreview = { fail("初始化不应移动窗口") },
            onSave = { saved = it.progress },
            onDone = {},
        ) as android.widget.LinearLayout
        assertEquals("角色大小 · 32%", (body.getChildAt(0) as android.widget.TextView).text.toString())
        assertEquals(17, (body.getChildAt(1) as android.widget.SeekBar).progress)
        assertNull(saved)
    }

    @Test fun idleWindowContainsOnlyTheTransparentRole() {
        val panel = CompanionOverlayPanel(ApplicationProvider.getApplicationContext())
        assertEquals(1, panel.childCount)
        assertSame(panel.model, panel.getChildAt(0))
        assertNull(panel.background)
        assertFalse(panel.model.isOpaque)
        panel.release()
    }
    @Test fun reopeningChatRestoresDraftWithoutWritingItBackAndKeepsFullReply() {
        val state = CompanionState(profile = CompanionProfile(draft = "从伙伴页继续"), messages = listOf(
            CompanionMessage("reply", "op", MessageRole.COMPANION, "长回复".repeat(200), ReplyStatus.COMPLETE, 0)))
        val first = CompanionOverlayChat(ApplicationProvider.getApplicationContext())
        val edits = mutableListOf<String>()
        first.onDraft = { edits += it }
        first.render(state)
        assertTrue(edits.isEmpty())
        assertEquals(state.messages.single().text, first.reply.text.toString())
        first.input.setText("窗口中继续写")
        assertEquals(listOf("窗口中继续写"), edits)
        first.render(state, updateDraft = false)
        assertEquals("窗口中继续写", first.input.text.toString())
        first.release()
        val reopened = CompanionOverlayChat(ApplicationProvider.getApplicationContext())
        reopened.render(state.copy(profile = state.profile.copy(draft = "窗口中继续写")))
        assertEquals("窗口中继续写", reopened.input.text.toString())
        reopened.release()
    }
    @Test fun shortChatUsesGlobalPaletteAndKeepsControlsWithinBounds() {
        val panel = CompanionOverlayChat(ApplicationProvider.getApplicationContext())
        panel.palette(DocumentPalette.GRAPHITE)
        panel.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.AT_MOST))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        assertTrue(panel.height <= 260)
        val controls = panel.send.parent as View
        assertTrue(controls.bottom <= panel.height)
        assertEquals(DocumentPalette.GRAPHITE.colors.ink.toArgb(), panel.input.currentTextColor)
        panel.release()
    }
    @Test fun resizeNeverPlacesTheRoleOutsideUsableBounds() {
        val bounds = Rect(12, 28, 420, 700)
        assertEquals(OverlayPlacement(100, 28), overlayPlacement(999, -90, 320, 400, bounds, true))
        assertEquals(OverlayPlacement(12, 400), overlayPlacement(16, 400, 212, 200, bounds, true))
        assertEquals(OverlayPlacement(12, 28), overlayPlacement(-20, 500, 600, 900, bounds, false))
        assertEquals(Rect(12, 28, 420, 700), bounds)
    }
    @Test fun repeatedWindowMeasureDoesNotShrinkTheChatOrMoveItsControls() {
        val chat = CompanionOverlayChat(ApplicationProvider.getApplicationContext())
        val width = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
        chat.measure(width, View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        val height = chat.measuredHeight
        repeat(5) {
            chat.measure(width, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            chat.layout(0, 0, chat.measuredWidth, chat.measuredHeight)
            assertEquals(height, chat.measuredHeight)
            assertTrue((chat.send.parent as View).bottom <= chat.height)
        }
    }

    @Test fun overlayWindowLayoutAdaptsWidthToModelAspectAndExpandsFullWidthInPassthrough() {
        val bounds = Rect(10, 40, 1090, 2040)
        val settings = OverlaySettings(heightFraction = 0.25f, xFraction = 0.5f, yFraction = 0.5f)
        val narrow = overlayWindowLayout(bounds, settings, modelAspect = 0.6f, passthrough = false, minHeightPx = 100)
        val wide = overlayWindowLayout(bounds, settings, modelAspect = 1.2f, passthrough = false, minHeightPx = 100)
        assertEquals(500, narrow.height)
        assertEquals(300, narrow.width)
        assertEquals(600, wide.width)
        assertTrue(wide.width > narrow.width)

        val full = overlayWindowLayout(bounds, settings, modelAspect = 0.75f, passthrough = true, minHeightPx = 100)
        assertEquals(bounds.left, full.x)
        assertEquals(bounds.width(), full.width)
        assertEquals(500, full.height)
    }

    @Test fun enteringAndLeavingPassthroughUpdatesWindowOpacityAndTouchFlagTogether() {
        val originalFlags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL
        val role = LayoutParams().apply { flags = originalFlags }

        role.applyCompanionOverlayTouchMode(true, maximumOpacity = 0.72f, sharesOpacity = false)
        assertEquals(originalFlags or LayoutParams.FLAG_NOT_TOUCHABLE, role.flags)
        assertEquals(0.72f, role.alpha, 0f)

        role.applyCompanionOverlayTouchMode(false, maximumOpacity = 0.72f, sharesOpacity = false)
        assertEquals(originalFlags, role.flags)
        assertEquals(1f, role.alpha, 0f)
    }

    @Test fun overlappingPassthroughRoleAndBubbleStayWithinSystemOpacityLimit() {
        val role = LayoutParams()
        val bubble = LayoutParams()
        for (limit in listOf(0.05f, 0.8f)) {
            role.applyCompanionOverlayTouchMode(true, limit, sharesOpacity = true)
            bubble.applyCompanionOverlayTouchMode(true, limit, sharesOpacity = true)
            val combinedOpacity = 1f - (1f - role.alpha) * (1f - bubble.alpha)
            assertTrue(combinedOpacity <= limit)
            assertTrue(role.alpha > 0f && bubble.alpha > 0f)
            assertEquals(LayoutParams.FLAG_NOT_TOUCHABLE, bubble.flags and LayoutParams.FLAG_NOT_TOUCHABLE)

            role.applyCompanionOverlayTouchMode(true, limit, sharesOpacity = false)
            assertEquals(limit, role.alpha, 0f)
        }

        role.applyCompanionOverlayTouchMode(true, maximumOpacity = 1f, sharesOpacity = true)
        assertEquals(1f, role.alpha, 0f)
    }
}
