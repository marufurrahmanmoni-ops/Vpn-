package com.moni.pocketmed.ui.screens

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MedicalInformation
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.core.device.DeviceInfo
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(c: AppContainer, onDone: (toModels: Boolean) -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    var accepted by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val device = remember { DeviceInfo.snapshot(ctx) }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp)) {
        LinearProgressIndicator(progress = { (page + 1) / 4f }, modifier = Modifier.fillMaxWidth())
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (page) {
                0 -> {
                    Icon(Icons.Outlined.MedicalInformation, null, Modifier.size(72.dp).align(Alignment.CenterHorizontally),
                        tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.welcome_body), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium)
                    val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !current.startsWith("bn"), onClick = {
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en"))
                        }, label = { Text("English") })
                        FilterChip(selected = current.startsWith("bn"), onClick = {
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("bn"))
                        }, label = { Text("বাংলা") })
                    }
                }
                1 -> {
                    Text(stringResource(R.string.disclaimer_title), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.disclaimer_body), style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { accepted = !accepted }) {
                        Checkbox(accepted, { accepted = it })
                        Text(stringResource(R.string.disclaimer_accept))
                    }
                }
                2 -> {
                    Text(stringResource(R.string.device_check), style = MaterialTheme.typography.headlineSmall)
                    DeviceSummary(device)
                }
                else -> {
                    Text(stringResource(R.string.privacy_title_short), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.privacy_onboarding), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.next_download), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (page > 0) OutlinedButton(onClick = { page-- }) { Text(stringResource(R.string.back)) }
            Spacer(Modifier.weight(1f))
            if (page < 3) {
                Button(enabled = page != 1 || accepted, onClick = { page++ }) { Text(stringResource(R.string.next)) }
            } else {
                OutlinedButton(onClick = { finish(c, scope) { onDone(false) } }) { Text(stringResource(R.string.later)) }
                Button(onClick = { finish(c, scope) { onDone(true) } }) { Text(stringResource(R.string.get_model)) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun finish(c: AppContainer, scope: kotlinx.coroutines.CoroutineScope, then: () -> Unit) {
    scope.launch {
        c.settings.update { it.copy(onboardingDone = true, disclaimerAccepted = true) }
        then()
    }
}
