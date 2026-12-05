package com.moni.pocketmed.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.work.WorkManager
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard
import kotlinx.coroutines.launch

@Composable
fun PrivacyScreen(c: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    var confirm by remember { mutableStateOf<Int?>(null) }
    var done by remember { mutableStateOf<String?>(null) }

    ScreenScaffold(stringResource(R.string.privacy_security), onBack) {
        SectionCard(stringResource(R.string.privacy_how)) {
            Text(stringResource(R.string.privacy_body), style = MaterialTheme.typography.bodyMedium)
        }
        SectionCard(stringResource(R.string.privacy_network)) {
            Text(stringResource(R.string.privacy_network_body), style = MaterialTheme.typography.bodyMedium)
        }
        SectionCard(stringResource(R.string.privacy_storage)) {
            Text(stringResource(R.string.privacy_storage_body), style = MaterialTheme.typography.bodyMedium)
        }
        SectionCard(stringResource(R.string.delete_data)) {
            OutlinedButton(onClick = { confirm = 1 }) { Text(stringResource(R.string.delete_all_chats)) }
            Button(onClick = { confirm = 2 }, colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                Text(stringResource(R.string.delete_everything))
            }
        }
    }

    confirm?.let { which ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (which == 1) R.string.delete_all_chats else R.string.delete_everything)) },
            text = { Text(stringResource(if (which == 1) R.string.delete_chats_body else R.string.delete_everything_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch {
                        c.chats.deleteEverything()
                        if (which == 2) {
                            WorkManager.getInstance(ctx).cancelAllWorkByTag("model-download")
                            c.engine.unload()
                            c.models.modelsDir.deleteRecursively(); c.models.modelsDir.mkdirs(); c.models.refresh()
                            c.settings.clearAll()
                            c.crypto.deleteKey()
                            ctx.cacheDir.deleteRecursively()
                        }
                        done = res.getString(R.string.deleted_done)
                    }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    done?.let { AlertDialog(onDismissRequest = { done = null }, text = { Text(it) },
        confirmButton = { TextButton(onClick = { done = null }) { Text(stringResource(R.string.ok)) } }) }
}
