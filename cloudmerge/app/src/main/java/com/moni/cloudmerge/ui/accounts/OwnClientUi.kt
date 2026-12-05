package com.moni.cloudmerge.ui.accounts

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.moni.cloudmerge.R
import com.moni.cloudmerge.data.auth.OAuthClient
import com.moni.cloudmerge.domain.model.DriveAccess
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role

/** Opens Google's sign-in page in the user's real browser (never a WebView). */
fun openInBrowser(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { context.startActivity(intent) } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.own_no_browser, Toast.LENGTH_LONG).show()
    }
}

@Composable
fun OwnClientCard(client: OAuthClient?, onEdit: () -> Unit, onGuide: () -> Unit, onClear: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.own_title), style = MaterialTheme.typography.titleSmall)
            Text(
                if (client == null) stringResource(R.string.own_off_desc)
                else stringResource(R.string.own_on_desc, client.clientId.substringBefore('-') + "-…"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit) { Text(stringResource(if (client == null) R.string.own_set_up else R.string.own_change)) }
                TextButton(onClick = onGuide) { Text(stringResource(R.string.own_guide)) }
                if (client != null) TextButton(onClick = onClear) { Text(stringResource(R.string.remove)) }
            }
        }
    }
}

/**
 * Adding an account: first how much of Drive CloudMerge may use, then how to sign in.
 * [browser] is false when only the phone's account list is available.
 */
@Composable
fun AddMethodDialog(initial: DriveAccess, browser: Boolean, onDismiss: () -> Unit, onPlay: (DriveAccess) -> Unit, onOwn: (DriveAccess) -> Unit) {
    var access by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.acc_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.access_choose), style = MaterialTheme.typography.titleSmall)
                AccessOption(access == DriveAccess.FULL, R.string.access_full, R.string.access_full_desc) { access = DriveAccess.FULL }
                AccessOption(access == DriveAccess.LIMITED, R.string.access_limited, R.string.access_limited_desc) { access = DriveAccess.LIMITED }
                if (browser) OutlinedButton(onClick = { onOwn(access) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.own_add_with_own)) }
                OutlinedButton(onClick = { onPlay(access) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.own_add_with_play)) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun AccessOption(selected: Boolean, title: Int, desc: Int, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, onClick = onSelect, role = Role.RadioButton), verticalAlignment = Alignment.Top) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
        Column {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun OwnClientDialog(current: OAuthClient?, onDismiss: () -> Unit, onGuide: () -> Unit, onSave: (String, String) -> Unit) {
    var id by remember { mutableStateOf(current?.clientId.orEmpty()) }
    var secret by remember { mutableStateOf(current?.clientSecret.orEmpty()) }
    val valid = runCatching { OAuthClient(id.trim(), null).looksValid }.getOrDefault(false)
    val context = androidx.compose.ui.platform.LocalContext.current
    val loadedMsg = stringResource(R.string.own_json_loaded)
    // The client JSON downloaded from Google Cloud Console fills both fields; nothing to copy by hand.
    val pickJson = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            // At most 64 KB: a client file is about 400 bytes. (readNBytes needs API 33.)
            val text = context.contentResolver.openInputStream(uri)!!.use { input ->
                val buf = ByteArray(64 * 1024); var n = 0
                while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                buf.decodeToString(0, n)
            }
            OAuthClient.fromClientJson(text)
        }.onSuccess { id = it.clientId; secret = it.clientSecret.orEmpty(); Toast.makeText(context, loadedMsg, Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(context, it.message ?: it.javaClass.simpleName, Toast.LENGTH_LONG).show() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.own_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.own_dialog_desc), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { pickJson.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.own_open_json))
                }
                OutlinedTextField(id, { id = it }, label = { Text(stringResource(R.string.own_client_id)) }, singleLine = true,
                    isError = id.isNotBlank() && !valid, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(secret, { secret = it }, label = { Text(stringResource(R.string.own_client_secret)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth())
                TextButton(onClick = onGuide) { Text(stringResource(R.string.own_guide)) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(id, secret) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun BrowserWaitDialog(onReopen: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.own_waiting_title)) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator()
                Text(stringResource(R.string.own_waiting_desc), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = onReopen) { Text(stringResource(R.string.own_reopen)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
