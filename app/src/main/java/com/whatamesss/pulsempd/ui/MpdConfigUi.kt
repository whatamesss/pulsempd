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
 * Loads and saves the MPD server/output fields, and offers the zero-config
 * defaults once on a fresh install or upgrade.
 */
object MpdConfigUi {

    fun bind(binding: ActivityMainBinding, scope: LifecycleCoroutineScope) {
        val context = binding.root.context
        val mpd = MpdPreferences.load(context)
        val applyDefaults = !MpdPreferences.defaultsApplied(context)

        binding.etMpdHost.setText(serverText(mpd, applyDefaults))
        binding.etMpdOutput.setText(mpd.outputName)
        if (!applyDefaults) return

        // Persist the server default before the slower reverse-DNS lookup, then
        // offer the output name once it is known. The marker makes the defaults
        // a one-time offer, so clearing a field keeps MPD off.
        save(context, binding)
        if (mpd.outputName.isNotBlank()) {
            MpdPreferences.markDefaultsApplied(context)
        } else {
            resolveOutputName(context, binding, scope)
        }
    }

    fun save(context: Context, binding: ActivityMainBinding) {
        MpdPreferences.save(
            context,
            MpdPreferences.configFrom(
                binding.etMpdHost.text?.toString().orEmpty(),
                binding.etMpdOutput.text?.toString().orEmpty(),
            )
        )
    }

    private fun resolveOutputName(
        context: Context,
        binding: ActivityMainBinding,
        scope: LifecycleCoroutineScope,
    ) {
        scope.launch {
            val name = withContext(Dispatchers.IO) { NetworkNames.defaultOutputName(context) }
            if (binding.etMpdOutput.text.isNullOrBlank()) {
                binding.etMpdOutput.setText(name)
            }
            // Typing over the default counts as a choice; do not offer it again.
            save(context, binding)
            MpdPreferences.markDefaultsApplied(context)
        }
    }

    private fun serverText(mpd: MpdPreferences.Config, applyDefaults: Boolean): String =
        when {
            mpd.host.isNotBlank() && mpd.port == MpdPreferences.DEFAULT_PORT -> mpd.host
            mpd.host.isNotBlank() -> "${mpd.host}:${mpd.port}"
            applyDefaults && mpd.port == MpdPreferences.DEFAULT_PORT ->
                MpdPreferences.DEFAULT_HOST
            applyDefaults -> "${MpdPreferences.DEFAULT_HOST}:${mpd.port}"
            else -> ""
        }
}
