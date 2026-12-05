package com.moni.pocketmed.ui.screens

import androidx.appcompat.app.AppCompatDelegate
import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.core.settings.AppSettings
import com.moni.pocketmed.core.settings.BackendPref
import com.moni.pocketmed.core.settings.PerformanceMode
import com.moni.pocketmed.core.settings.ThemeMode
import com.moni.pocketmed.ui.Routes
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(c: AppContainer, onBack: () -> Unit, navigate: (String) -> Unit) {
    val s by c.settings.settings.collectAsState(initial = AppSettings())
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    /** Changes that need the engine re-created (backend, context, threads). */
    fun engineChange(t: (AppSettings) -> AppSettings) = scope.launch { c.settings.update(t); c.engine.unload() }
    /** Changes that only need a new conversation (sampling). */
    fun samplerChange(t: (AppSettings) -> AppSettings) = scope.launch { c.settings.update(t); c.engine.invalidateConversation() }
    fun change(t: (AppSettings) -> AppSettings) = scope.launch { c.settings.update(t) }

    ScreenScaffold(stringResource(R.string.settings), onBack) {
        SectionCard(stringResource(R.string.appearance)) {
            Text(stringResource(R.string.theme))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { m ->
                    FilterChip(s.theme == m, { change { it.copy(theme = m) } }, label = {
                        Text(stringResource(when (m) {
                            ThemeMode.SYSTEM -> R.string.theme_system; ThemeMode.LIGHT -> R.string.theme_light
                            ThemeMode.DARK -> R.string.theme_dark; ThemeMode.AMOLED -> R.string.theme_amoled
                        }))
                    })
                }
            }
            Text(stringResource(R.string.font_size, (s.fontScale * 100).toInt()))
            Slider(s.fontScale, { v -> change { it.copy(fontScale = (v * 20).toInt() / 20f) } }, valueRange = 0.85f..1.5f)
            Text(stringResource(R.string.language))
            val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!current.startsWith("bn"), { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en")) }, label = { Text("English") })
                FilterChip(current.startsWith("bn"), { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("bn")) }, label = { Text("বাংলা") })
            }
        }

        SectionCard(stringResource(R.string.speed)) {
            SwitchRow(stringResource(R.string.short_answers), s.shortAnswers) { v -> samplerChange { it.copy(shortAnswers = v) } }
            Text(stringResource(R.string.short_answers_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SwitchRow(stringResource(R.string.preload_model), s.preloadModel) { v -> change { it.copy(preloadModel = v) } }
            Text(stringResource(R.string.preload_model_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.speed_tips), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(stringResource(R.string.inference)) {
            Text(stringResource(R.string.backend))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackendPref.entries.forEach { b ->
                    FilterChip(s.backend == b, { engineChange { it.copy(backend = b) } }, label = { Text(b.name.lowercase().replaceFirstChar { it.uppercase() }) })
                }
            }
            Text(stringResource(R.string.backend_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.performance_mode))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PerformanceMode.entries.forEach { p ->
                    FilterChip(s.performanceMode == p, { engineChange { it.copy(performanceMode = p) } }, label = {
                        Text(stringResource(when (p) {
                            PerformanceMode.LOW_MEMORY -> R.string.mode_low_memory; PerformanceMode.BALANCED -> R.string.mode_balanced
                            PerformanceMode.HIGH_PERFORMANCE -> R.string.mode_high; PerformanceMode.BATTERY_SAVER -> R.string.mode_battery
                        }))
                    })
                }
            }
            Text(stringResource(R.string.context_window))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 2048, 4096, 8192, 16384).forEach { n ->
                    FilterChip(s.contextTokens == n, { engineChange { it.copy(contextTokens = n) } },
                        label = { Text(if (n == 0) stringResource(R.string.auto) else "$n") })
                }
            }
            Text(stringResource(R.string.temperature_v, "%.2f".format(s.temperature)))
            Slider(s.temperature, { v -> samplerChange { it.copy(temperature = (v * 20).toInt() / 20f) } }, valueRange = 0f..1.5f)
            Text(stringResource(R.string.top_k_v, s.topK))
            Slider(s.topK.toFloat(), { v -> samplerChange { it.copy(topK = v.toInt()) } }, valueRange = 1f..100f)
            Text(stringResource(R.string.top_p_v, "%.2f".format(s.topP)))
            Slider(s.topP, { v -> samplerChange { it.copy(topP = (v * 100).toInt() / 100f) } }, valueRange = 0.1f..1f)
            Text(stringResource(R.string.max_output_v, s.maxOutputTokens))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(256, 512, 1024, 2048, 4096).forEach { n ->
                    FilterChip(s.maxOutputTokens == n, { samplerChange { it.copy(maxOutputTokens = n) } }, label = { Text("$n") })
                }
            }
        }

        SectionCard(stringResource(R.string.attachments)) {
            Text(stringResource(R.string.max_attachment_v, s.maxAttachmentMb))
            Slider(s.maxAttachmentMb.toFloat(), { v -> change { it.copy(maxAttachmentMb = v.toInt()) } }, valueRange = 5f..200f)
            Text(stringResource(R.string.pdf_pages_v, s.pdfMaxPages))
            Slider(s.pdfMaxPages.toFloat(), { v -> change { it.copy(pdfMaxPages = v.toInt()) } }, valueRange = 1f..8f, steps = 6)
        }

        SectionCard(stringResource(R.string.voice)) {
            Text(stringResource(R.string.speech_rate_v, "%.1f".format(s.speechRate)))
            Slider(s.speechRate, { v -> change { it.copy(speechRate = (v * 10).toInt() / 10f) } }, valueRange = 0.5f..2f)
            Text(stringResource(R.string.tts_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        var askWeb by rememberSaveable { mutableStateOf(false) }
        SectionCard(stringResource(R.string.web_access)) {
            SwitchRow(stringResource(R.string.web_enable), s.webEnabled) { v ->
                if (v) askWeb = true else change { it.copy(webEnabled = false) }
            }
            Text(stringResource(R.string.web_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s.webEnabled) {
                SwitchRow(stringResource(R.string.web_src_wikipedia), s.webWikipedia) { v -> change { it.copy(webWikipedia = v) } }
                SwitchRow(stringResource(R.string.web_src_pubmed), s.webPubmed) { v -> change { it.copy(webPubmed = v) } }
                SwitchRow(stringResource(R.string.web_src_general), s.webGeneral) { v -> change { it.copy(webGeneral = v) } }
                Text(stringResource(R.string.web_general_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (askWeb) androidx.compose.material3.AlertDialog(
            onDismissRequest = { askWeb = false },
            title = { Text(stringResource(R.string.web_consent_title)) },
            text = { Text(stringResource(R.string.web_consent_body)) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = {
                askWeb = false; change { it.copy(webEnabled = true) }
            }) { Text(stringResource(R.string.web_consent_ok)) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { askWeb = false }) { Text(stringResource(R.string.cancel)) } },
        )

        SectionCard(stringResource(R.string.downloads)) {
            SwitchRow(stringResource(R.string.wifi_only), s.wifiOnlyDownloads) { v -> change { it.copy(wifiOnlyDownloads = v) } }
        }

        SectionCard(stringResource(R.string.security)) {
            val canAuth = BiometricManager.from(ctx).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            ) == BiometricManager.BIOMETRIC_SUCCESS
            SwitchRow(stringResource(R.string.app_lock), s.appLock, enabled = canAuth) { v -> change { it.copy(appLock = v) } }
            Text(stringResource(if (canAuth) R.string.app_lock_note else R.string.app_lock_unavailable),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.TextButton(onClick = { navigate(Routes.PRIVACY) }) { Text(stringResource(R.string.privacy_security)) }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled)
    }
}
