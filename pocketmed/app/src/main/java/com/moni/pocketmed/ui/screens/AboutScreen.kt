package com.moni.pocketmed.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.moni.pocketmed.BuildConfig
import com.moni.pocketmed.R
import com.moni.pocketmed.ui.Routes
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard

@Composable
fun AboutScreen(onBack: () -> Unit, navigate: (String) -> Unit) {
    ScreenScaffold(stringResource(R.string.about), onBack) {
        SectionCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(
                    painter = painterResource(R.drawable.developer_photo),
                    contentDescription = stringResource(R.string.developer_photo_desc),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(132.dp).clip(CircleShape)
                        .border(3.dp, MaterialTheme.colorScheme.primary, CircleShape),
                )
                Text(stringResource(R.string.developer_name), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.developer_role), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SectionCard(stringResource(R.string.app_name)) {
            Text(stringResource(R.string.version_v, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.about_body), style = MaterialTheme.typography.bodyMedium)
        }
        SectionCard(stringResource(R.string.models_credit_title)) {
            Text(stringResource(R.string.models_credit), style = MaterialTheme.typography.bodyMedium)
        }
        SectionCard(stringResource(R.string.disclaimer_title)) {
            Text(stringResource(R.string.disclaimer_body), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = { navigate(Routes.LICENSES) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.open_source_licenses))
        }
        Text(stringResource(R.string.made_with), style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private data class Lib(val name: String, val license: String, val use: String)

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val libs = listOf(
        Lib("LiteRT-LM (Google AI Edge)", "Apache License 2.0", "On-device LLM runtime"),
        Lib("LiteRT", "Apache License 2.0", "Neural network runtime used by LiteRT-LM"),
        Lib("Gson", "Apache License 2.0", "JSON (dependency of LiteRT-LM)"),
        Lib("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Apache License 2.0", "Language and libraries"),
        Lib("AndroidX: Jetpack Compose, Material 3, Navigation, Lifecycle", "Apache License 2.0", "User interface"),
        Lib("AndroidX: Room, DataStore, WorkManager, Biometric, AppCompat", "Apache License 2.0", "Storage, background downloads, app lock"),
        Lib("OkHttp", "Apache License 2.0", "Model downloads"),
        Lib("Coil", "Apache License 2.0", "Image thumbnails"),
        Lib("MedGemma 2 model weights (Google)", "Health AI Developer Foundations terms of use", "Downloaded by the user; not bundled"),
        Lib("Gemma 4 model weights (Google)", "Apache License 2.0", "Downloaded by the user; not bundled"),
        Lib("Qwen3.5 model weights (Alibaba Qwen)", "Apache License 2.0", "Downloaded by the user; not bundled"),
        Lib("jsoup", "MIT License", "Reading web pages and search results"),
        Lib("DeepSeek R1 Distill model weights (DeepSeek)", "MIT License", "Downloaded by the user; not bundled"),
    )
    ScreenScaffold(stringResource(R.string.open_source_licenses), onBack) {
        libs.forEach { l ->
            SectionCard(l.name) {
                Text(l.license, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Text(l.use, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(stringResource(R.string.apache_note), style = MaterialTheme.typography.bodySmall)
    }
}
