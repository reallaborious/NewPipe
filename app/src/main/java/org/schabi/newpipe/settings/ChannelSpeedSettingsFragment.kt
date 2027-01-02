// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.settings

import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.player.helper.ChannelSpeeds
import org.schabi.newpipe.player.helper.PlayerHelper

class ChannelSpeedSettingsFragment : BasePreferenceFragment() {
    @androidx.annotation.VisibleForTesting
    internal var editor: AlertDialog? = null
        private set

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            setTitle(R.string.channel_speed_title)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroyView() {
        editor?.dismiss()
        editor = null
        super.onDestroyView()
    }

    private fun refresh() {
        val context = requireContext()
        val screen = requireNotNull(preferenceScreen)
        screen.removeAll()
        screen.addPreference(
            Preference(context).apply {
                isIconSpaceReserved = false
                isSelectable = false
                title = getString(R.string.channel_speed_default, PlayerHelper.formatSpeed(ChannelSpeeds.global(context).toDouble()))
                setSummary(R.string.channel_speed_help)
            }
        )
        for (entry in ChannelSpeeds.entries(defaultPreferences)) {
            val owner = entry.channel
            val service = runCatching { NewPipe.getService(owner.service).serviceInfo.name }.getOrDefault(owner.service.toString())
            screen.addPreference(
                Preference(context).apply {
                    isIconSpaceReserved = false
                    title = owner.name
                    summary = getString(R.string.channel_speed_entry, PlayerHelper.formatSpeed(entry.speed.toDouble()), service, owner.url)
                    setOnPreferenceClickListener {
                        edit(entry)
                        true
                    }
                }
            )
        }
    }

    private fun edit(entry: ChannelSpeeds.Entry) {
        val input = EditText(requireContext()).apply {
            id = R.id.channel_speed_input
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(entry.speed.toString())
            selectAll()
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(entry.channel.name)
            .setMessage(R.string.channel_speed_range)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.play_queue_remove) { _, _ ->
                ChannelSpeeds.save(defaultPreferences, entry.channel, null)
                refresh()
            }
            .setPositiveButton(R.string.ok, null)
            .show()
        editor = dialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val speed = input.text.toString().trim().replace(',', '.').toFloatOrNull()
            if (speed == null || speed !in 0.1f..3f) {
                input.error = getString(R.string.channel_speed_range)
            } else {
                ChannelSpeeds.save(defaultPreferences, entry.channel, speed)
                dialog.dismiss()
                refresh()
            }
        }
    }
}
