package com.whatamesss.pulsempd.ui

import android.content.Context
import androidx.lifecycle.LifecycleCoroutineScope
import com.whatamesss.pulsempd.databinding.ActivityMainBinding
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.NetworkNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads and saves the combined MPD server/output field, and offers the
 * zero-configuration defaults once on a fresh install or upgrade.
 */
object MpdConfigUi {

    fun bind(binding: ActivityMainBinding, scope: LifecycleCoroutineScope) {
        val context = binding.root.context
        val mpd = MpdPreferences.load(context)
        val applyDefaults = !MpdPreferences.defaultsApplied(context)
        val initial = if (applyDefaults && mpd.host.isBlank()) {
            mpd.copy(host = MpdPreferences.DEFAULT_HOST)
        } else {
            mpd
        }
        val initialText = MpdPreferences.combinedField(initial)
        binding.etMpd.setText(initialText)
        if (!applyDefaults) return

        // Persist the server default before the slower reverse-DNS lookup, then
        // offer the output name once it is known. The marker makes the defaults
        // a one-time offer, so clearing the field keeps MPD off.
        save(context, binding)
        if (mpd.outputName.isNotBlank()) {
            MpdPreferences.markDefaultsApplied(context)
        } else {
            resolveOutputName(context, binding, scope, initial, initialText)
        }
    }

    fun save(context: Context, binding: ActivityMainBinding) {
        MpdPreferences.save(
            context,
            MpdPreferences.configFrom(binding.etMpd.text?.toString().orEmpty())
        )
    }

    private fun resolveOutputName(
        context: Context,
        binding: ActivityMainBinding,
        scope: LifecycleCoroutineScope,
        initial: MpdPreferences.Config,
        initialText: String,
    ) {
        scope.launch {
            val name = withContext(Dispatchers.IO) { NetworkNames.defaultOutputName(context) }
            if (binding.etMpd.text?.toString().orEmpty().trim() == initialText.trim()) {
                binding.etMpd.setText(
                    MpdPreferences.combinedField(initial.copy(outputName = name))
                )
            }
            // Typing over the default counts as a choice; do not offer it again.
            save(context, binding)
            MpdPreferences.markDefaultsApplied(context)
        }
    }
}
