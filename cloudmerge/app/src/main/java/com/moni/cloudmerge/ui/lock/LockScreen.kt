package com.moni.cloudmerge.ui.lock

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.moni.cloudmerge.R
import com.moni.cloudmerge.data.security.SecurityRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-screen gate shown while [SecurityRepository.locked] is true. */
@Composable
fun LockScreen(security: SecurityRepository) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val wrong = stringResource(R.string.lock_wrong_pin)
    val title = stringResource(R.string.lock_biometric_title)
    val waitFmt = stringResource(R.string.lock_wait)
    val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    val canBiometric = remember { BiometricManager.from(context).canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS }

    fun prompt() {
        val act = activity ?: return
        val p = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = security.unlock()
        })
        p.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setAllowedAuthenticators(authenticators).build())
    }
    LaunchedEffect(Unit) { if (canBiometric) prompt() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.lock_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(24.dp))
            if (security.hasPin()) {
                OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(12); error = null }, label = { Text(stringResource(R.string.lock_pin_hint)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), isError = error != null,
                    supportingText = { error?.let { Text(it) } })
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    val entered = pin
                    scope.launch {
                        val wait = withContext(Dispatchers.Default) { security.verifyPin(entered) }
                        pin = ""
                        error = when (wait) { null -> null; 0L -> wrong; else -> waitFmt.format(wait.toInt()) }
                    }
                }, enabled = pin.length >= 4) { Text(stringResource(R.string.lock_unlock)) }
            }
            if (canBiometric) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = ::prompt) { Text(stringResource(R.string.lock_use_biometric)) }
            }
        }
    }
}
