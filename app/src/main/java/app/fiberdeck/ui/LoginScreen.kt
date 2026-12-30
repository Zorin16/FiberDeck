package app.fiberdeck.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun LoginScreen(
    state: UiState,
    onConnect: (host: String, username: String, password: String, remember: Boolean) -> Unit,
    onDismissError: () -> Unit,
    onForgetProfile: () -> Unit,
) {
    var host by rememberSaveable(state.host) { mutableStateOf(state.host) }
    var username by rememberSaveable(state.username) { mutableStateOf(state.username) }
    var password by rememberSaveable { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var rememberProfile by rememberSaveable { mutableStateOf(true) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(76.dp),
        ) {
            Icon(
                Icons.Rounded.Router,
                contentDescription = null,
                modifier = Modifier
                    .padding(18.dp)
                    .size(40.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "FiberDeck",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            "Control your Huawei HG8245 from this phone, on your home Wi-Fi.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))

        AnimatedVisibility(
            visible = !state.onWifi,
            enter = fadeIn(tween(250)) + expandVertically(tween(250)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.WifiOff, contentDescription = null)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "You do not seem to be on Wi-Fi. Connect to the router's " +
                            "Wi-Fi first — the panel cannot be reached over mobile data.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        ErrorBanner(state.error, onDismissError)
        if (state.error != null && state.loginDiagnostics != null) {
            val clipboard = LocalClipboardManager.current
            var copied by rememberSaveable { mutableStateOf(false) }
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(state.loginDiagnostics))
                    copied = true
                },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(
                    if (copied) "Diagnostics copied — paste them in chat"
                    else "Copy login diagnostics",
                )
            }
        }
        if (state.error != null) Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Router username") },
            singleLine = true,
            enabled = !state.connecting,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Router password") },
            singleLine = true,
            enabled = !state.connecting,
            shape = RoundedCornerShape(16.dp),
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                        if (passwordVisible) {
                            Icons.Rounded.VisibilityOff
                        } else {
                            Icons.Rounded.Visibility
                        },
                        contentDescription = if (passwordVisible) {
                            "Hide password"
                        } else {
                            "Show password"
                        },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Remember on this phone",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = rememberProfile,
                onCheckedChange = { rememberProfile = it },
                enabled = !state.connecting,
            )
        }
        Text(
            "The password is stored encrypted with the Android Keystore and " +
                "is only ever sent to the router on your home network.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { onConnect(host, username, password, rememberProfile) },
            enabled = !state.connecting && host.isNotBlank() &&
                username.isNotBlank() && password.isNotEmpty(),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            if (state.connecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(12.dp))
                Text("Connecting to router…")
            } else {
                Text("Connect", style = MaterialTheme.typography.titleMedium)
            }
        }
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = { advancedOpen = !advancedOpen },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text(if (advancedOpen) "Hide gateway address" else "Gateway address: $host")
        }
        AnimatedVisibility(
            visible = advancedOpen,
            enter = fadeIn(tween(250)) + expandVertically(tween(250)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Gateway IP address") },
                    supportingText = {
                        Text(
                            state.detectedGateway?.let {
                                "Detected from Wi-Fi: $it. HG-series default is 192.168.100.1."
                            } ?: "HG-series default is 192.168.100.1.",
                        )
                    },
                    singleLine = true,
                    enabled = !state.connecting,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.hasSavedProfile) {
                    TextButton(onClick = onForgetProfile) {
                        Text("Forget saved router login")
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Note: the router allows one admin session at a time, so connecting " +
                "here signs the browser panel out, and the other way round.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
