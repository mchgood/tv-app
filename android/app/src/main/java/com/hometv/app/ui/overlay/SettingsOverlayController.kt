package com.hometv.app.ui.overlay

import com.hometv.app.ui.ElderModePolicy

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import com.hometv.app.R
import com.hometv.app.databinding.OverlaySettingsBinding

/**
 * 电视端设置面板独立控制器（票据 09 开机自启、票据 30 远程故障诊断授权）。
 * 挂载于 activity_main 预留的 secondaryPanelContainer，与其它二级面板互不冲突。
 */
class SettingsOverlayController(
    private val container: ViewGroup,
    private val onToggleAutoStart: () -> Unit,
    private val onClose: () -> Unit,
    private val onToggleDiagnostics: () -> Unit = {},
) {
    private val binding: OverlaySettingsBinding =
        OverlaySettingsBinding.inflate(LayoutInflater.from(container.context), container, true)

    private var lastVisible: Boolean = false
    private val textSizes = with(binding) {
        ElderTextSizes(settingsTitle, settingsBackHint, settingsAutoStartLabel,
            settingsAutoStartValue, settingsAutoStartHint, settingsBackButton)
    }

    private fun renderMode(elder: Boolean) = with(binding) {
        if (!textSizes.applyMode(elder)) return@with
        val hide = ElderModePolicy.shouldHideAdvancedSettings(elder)
        val moveFocus = hide && (settingsPlayerOptions.hasFocus() || settingsUpdate.hasFocus() || settingsDiagnosticsItem.hasFocus())
        val advancedVisibility = if (hide) View.GONE else View.VISIBLE
        settingsPlayerOptions.visibility = advancedVisibility
        settingsUpdate.visibility = advancedVisibility
        settingsDiagnosticsItem.visibility = advancedVisibility
        settingsDiagnosticsHint.visibility = advancedVisibility
        settingsAutoStartItem.nextFocusDownId = if (hide) settingsBackButton.id else settingsUpdate.id
        settingsBackButton.nextFocusUpId = if (hide) settingsAutoStartItem.id else settingsPlayerOptions.id
        settingsAutoStartHint.text = ElderModePolicy.settingsAutoStartHint(elder)
        settingsBackHint.text = ElderModePolicy.settingsBackHint(elder)
        if (moveFocus) settingsAutoStartItem.requestFocus()
    }

    init {
        binding.settingsAutoStartItem.setOnClickListener {
            onToggleAutoStart()
        }
        binding.settingsDiagnosticsItem.setOnClickListener {
            onToggleDiagnostics()
        }
        binding.settingsBackButton.setOnClickListener {
            onClose()
        }
    }

    fun render(
        visible: Boolean,
        autoStartEnabled: Boolean,
        diagnosticsEnabled: Boolean = false,
        elderMode: Boolean = false,
    ) {
        renderMode(elderMode)
        val context = binding.settingsOverlayRoot.context
        binding.settingsAutoStartValue.text = if (autoStartEnabled) {
            context.getString(R.string.settings_state_enabled)
        } else {
            context.getString(R.string.settings_state_disabled)
        }
        val stateColorRes = if (autoStartEnabled) R.color.accent_active else R.color.text_secondary
        binding.settingsAutoStartValue.setTextColor(ContextCompat.getColor(context, stateColorRes))

        binding.settingsDiagnosticsValue.text = if (diagnosticsEnabled) {
            context.getString(R.string.settings_state_enabled)
        } else {
            context.getString(R.string.settings_state_disabled)
        }
        val diagColorRes = if (diagnosticsEnabled) R.color.accent_active else R.color.text_secondary
        binding.settingsDiagnosticsValue.setTextColor(ContextCompat.getColor(context, diagColorRes))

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
