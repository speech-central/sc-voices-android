// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices

import android.app.Activity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout

internal fun Activity.setSafeContent(content: View) {
    window.setDecorFitsSystemWindows(false)
    val frame = FrameLayout(this)
    frame.addView(content, -1, -1)
    frame.setOnApplyWindowInsetsListener { view, insets ->
        val edges = insets.getInsets(WindowInsets.Type.systemBars() or
            WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
        insets
    }
    setContentView(frame)
    frame.requestApplyInsets()
}
