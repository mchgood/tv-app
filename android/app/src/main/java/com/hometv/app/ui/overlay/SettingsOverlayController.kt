package com.hometv.app.ui.overlay

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import com.hometv.app.R
import com.hometv.app.databinding.OverlaySettingsBinding

/**
 * 电视端设置面板独立控制器（票据 09：设备级“开机自动启动”开关及厂商限制说明）。
 * 挂载于 activity_main 预留的 secondaryPanelContainer，与其它二级面板互不冲突。
 */
class SettingsOverlayController(
    private val container: ViewGroup,
    private val onToggleAutoStart: () -> Unit,
    private val onClose: () -> Unit,
) {
    private val binding: OverlaySettingsBinding =
        OverlaySettingsBinding.inflate(LayoutInflater.from(container.context), container, true)

    private var lastVisible: Boolean = false

    init {
        binding.settingsAutoStartItem.setOnClickListener {
            onToggleAutoStart()
        }
        binding.settingsBackButton.setOnClickListener {
            onClose()
        }
    }

    fun render(visible: Boolean, autoStartEnabled: Boolean) {
        val context = binding.settingsOverlayRoot.context
        binding.settingsAutoStartValue.text = if (autoStartEnabled) {
            context.getString(R.string.settings_state_enabled)
        } else {
            context.getString(R.string.settings_state_disabled)
        }
        val stateColorRes = if (autoStartEnabled) R.color.accent_active else R.color.text_secondary
        binding.settingsAutoStartValue.setTextColor(ContextCompat.getColor(context, stateColorRes))

        if (visible) {
            container.visibility = View.VISIBLE
            binding.settingsOverlayRoot.visibility = View.VISIBLE
            if (!lastVisible) {
                binding.settingsAutoStartItem.requestFocus()
            }
            lastVisible = true
        } else {
            binding.settingsOverlayRoot.visibility = View.GONE
            lastVisible = false
            if (!hasOtherVisibleChild()) {
                container.visibility = View.GONE
            }
        }
    }

    fun showDeviceLabel(label: String) {
        binding.settingsTitle.text = "设置 · 设备 $label"
    }

    fun isVisible(): Boolean = binding.settingsOverlayRoot.visibility == View.VISIBLE

    private fun hasOtherVisibleChild(): Boolean {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child !== binding.settingsOverlayRoot && child.visibility == View.VISIBLE) {
                return true
            }
        }
        return false
    }
}
