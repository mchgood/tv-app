package com.hometv.app.ui.overlay

import android.util.TypedValue
import android.widget.TextView
import com.hometv.app.ui.ElderModePolicy

/** 以布局初始字号为基准，重复刷新或切换模式时不累积缩放。 */
internal class ElderTextSizes(vararg views: TextView) {
    private val originals = views.map { it to it.textSize }
    private var lastMode = false

    fun applyMode(elder: Boolean): Boolean {
        if (lastMode == elder) return false
        lastMode = elder
        for ((view, size) in originals) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, ElderModePolicy.scaledSizePx(size, elder))
        }
        return true
    }
}
