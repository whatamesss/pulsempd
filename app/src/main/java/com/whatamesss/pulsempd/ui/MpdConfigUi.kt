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
 * Loads and saves the MPD server field and the PulseAudio line's MPD output
 * field (an optional `:localport` suffix overrides the default local port),
 * and offers the zero-configuration defaults once on a fresh install or
 * upgrade.
 */
object MpdConfigUi {

    fun bind(binding: ActivityMainBinding, scope: LifecycleCoroutineScope) {
        val context = binding.root.context
        val mpd = MpdPreferences.load(context)
        val port = PortPreferences.load(context)
        val applyDefaults = !MpdPreferences.defaultsApplied(context)
        val initial = if (applyDefaults && mpd.host.isBlank()) {
            mpd.copy(host = MpdPreferences.DEFAULT_HOST)
        } else {
            mpd
        }
        binding.etMpd.setText(MpdPreferences.serverField(initial))
        val initialPulseText = PulseOutputField.format(initial.outputName, port)
        binding.etPort.setText(initialPulseText)
        if (!applyDefaults) return

        // Persist the server and port defaults before the slower reverse-DNS
        // lookup, then offer the output name once it is known. The marker makes
        // the defaults a one-time offer, so clearing the fields keeps MPD off.
        save(context, binding)
        if (mpd.outputName.isNotBlank()) {
            MpdPreferences.markDefaultsApplied(context)
        } else {
            resolveOutputName(context, binding, scope, initialPulseText, port)
        }
    }

    /** Reads the current server and PulseAudio fields without saving them. */
    fun configFromFields(binding: ActivityMainBinding): MpdPreferences.Config {
        val pulse = PulseOutputField.parse(binding.etPort.text?.toString())
        return MpdPreferences.configFrom(
            binding.etMpd.text?.toString().orEmpty(),
            pulse.outputName,
        )
    }

    /** Saves both fields and returns the resolved local port. */
    fun save(context: Context, binding: ActivityMainBinding): Int {
        val pulse = PulseOutputField.parse(binding.etPort.text?.toString())
        val mpd = MpdPreferences.configFrom(
            binding.etMpd.text?.toString().orEmpty(),
            pulse.outputName,
        )
        MpdPreferences.save(context, mpd)
        val normalizedServer = MpdPreferences.serverField(mpd)
        if (binding.etMpd.text?.toString() != normalizedServer) {
            binding.etMpd.setText(normalizedServer)
        }
        PortPreferences.save(context, pulse.port)
        return pulse.port
    }

    private fun resolveOutputName(
        context: Context,
        binding: ActivityMainBinding,
        scope: LifecycleCoroutineScope,
        initialText: String,
        port: Int,
    ) {
        scope.launch {
            val name = withContext(Dispatchers.IO) { NetworkNames.defaultOutputName(context) }
            if (binding.etPort.text?.toString().orEmpty().trim() == initialText.trim()) {
                binding.etPort.setText(PulseOutputField.format(name, port))
            }
            // Typing over the default counts as a choice; do not offer it again.
            save(context, binding)
            MpdPreferences.markDefaultsApplied(context)
        }
    }
}
