package com.elio.lifearchive.core.markdown

import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView

/** 保留 WebView 原有的选区菜单及定位，仅增加一个显式的本地选区操作。 */
internal class MarkdownSelectionWebView(context: Context) : WebView(context) {
    var selectionActionLabel: String? = null
    var captureSelection: ((ActionMode) -> Unit)? = null

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? = super.startActionMode(wrap(callback))

    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? =
        super.startActionMode(wrap(callback), type)

    private fun wrap(callback: ActionMode.Callback): ActionMode.Callback =
        if (captureSelection == null || callback is SelectionCallback) callback else SelectionCallback(callback)

    private inner class SelectionCallback(private val delegate: ActionMode.Callback) : ActionMode.Callback2() {
        private var requested = false

        private fun attach(mode: ActionMode, menu: Menu): Boolean {
            val label = selectionActionLabel ?: return false
            if ((mode.type == ActionMode.TYPE_FLOATING || menu.findItem(android.R.id.copy) != null) && menu.findItem(ASK) == null) {
                menu.add(Menu.NONE, ASK, Menu.NONE, label)
                return true
            }
            return false
        }

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean =
            delegate.onCreateActionMode(mode, menu).also { if (it) attach(mode, menu) }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val changed = delegate.onPrepareActionMode(mode, menu)
            return attach(mode, menu) || changed
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val capture = captureSelection
            if (item.itemId != ASK || capture == null) return delegate.onActionItemClicked(mode, item)
            if (!requested) {
                requested = true
                capture(mode)
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) = delegate.onDestroyActionMode(mode)

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (delegate is ActionMode.Callback2) delegate.onGetContentRect(mode, view, outRect)
            else super.onGetContentRect(mode, view, outRect)
        }
    }

    private companion object { const val ASK = 0x19a001 }
}
