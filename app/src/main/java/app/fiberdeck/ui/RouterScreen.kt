package app.fiberdeck.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.fiberdeck.router.WifiControl

/**
 * Router tab (Batch 3): reboot with reconnect wait, and change the
 * router login password with one-login verification. Both actions are
 * discovery-driven; unavailable firmware pages say so honestly.
 */
@Composable
fun RouterScreen(
    state: UiState,
    onLoadActions: () -> Unit,
    onRefreshActions: () -> Unit,
    onReboot: () -> Unit,
    onDismissRebootPhase: () -> Unit,
    onChangeLoginPassword: (String, String) -> Unit,
    onUpdateSavedProfilePassword: (String) -> Unit,
    onDismissMessage: () -> Unit,
    rebootConfirmRequested: Boolean = false,
    onConsumeRebootConfirm: () -> Unit = {},
) {
    LaunchedEffect(Unit) { onLoadActions() }
    val busy = state.busyAction != null

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "banner") {
            ActionMessageBanner(state.actionMessage, onDismissMessage, state.fullDiagnostics)
        }
        item(key = "header") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Router",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "${state.username} @ ${state.host}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onRefreshActions,
                    enabled = !state.routerActionsLoading,
                ) {
                    if (state.routerActionsLoading) {
                        CircularProgressIndicator(
                            Modifier.size(22.dp), strokeWidth = 2.5.dp,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "Refresh router actions",
                        )
                    }
                }
            }
        }
        item(key = "reboot") {
            RebootCard(
                state, busy, onReboot, onDismissRebootPhase,
                rebootConfirmRequested, onConsumeRebootConfirm,
            )
        }
        item(key = "login-password") {
            LoginPasswordCard(
                state, busy, onChangeLoginPassword,
                onUpdateSavedProfilePassword,
            )
        }
    }
}

@Composable
private fun RebootCard(
    state: UiState,
    busy: Boolean,
    onReboot: () -> Unit,
    onDismissRebootPhase: () -> Unit,
    rebootConfirmRequested: Boolean = false,
    onConsumeRebootConfirm: () -> Unit = {},
) {
    var confirm by remember { mutableStateOf(false) }
    // Quick Settings reboot tile: opens this confirmation only, once
    // router actions have loaded. Never reboots without the tap below.
    LaunchedEffect(rebootConfirmRequested, state.routerActions) {
        if (rebootConfirmRequested && state.routerActions != null &&
            state.rebootPhase == RebootPhase.IDLE
        ) {
            confirm = true
            onConsumeRebootConfirm()
        }
    }
    val actions = state.routerActions
    SectionCard("Reboot router") {
        Text(
            "Restarts the router. Internet and Wi-Fi drop for about " +
                "1-2 minutes while it boots and reconnects to the " +
                "fiber. Settings are kept.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (actions != null && !actions.rebootAvailable &&
            actions.rebootReason != null
        ) {
            Spacer(Modifier.height(8.dp))
            Text(
                actions.rebootReason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        AnimatedContent(
            targetState = state.rebootPhase,
            transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(180)) },
            label = "rebootPhase",
        ) { phase ->
            when (phase) {
                RebootPhase.IDLE -> Button(
                    onClick = { confirm = true },
                    enabled = !busy && actions != null,
                ) {
                    Icon(
                        Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Reboot router")
                }
                RebootPhase.WAITING -> Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val transition = rememberInfiniteTransition(label = "rebootSpin")
                        val angle by transition.animateFloat(
                            initialValue = 0f,
                            targetValue = 360f,
                            animationSpec = infiniteRepeatable(
                                tween(1_600, easing = LinearEasing),
                                RepeatMode.Restart,
                            ),
                            label = "rebootAngle",
                        )
                        Icon(
                            Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(28.dp)
                                .rotate(angle),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                "Reboot sent — waiting for the router…",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "${state.rebootElapsedSeconds}s elapsed. " +
                                    "Keep this phone near the router so " +
                                    "it rejoins Wi-Fi. FiberDeck checks " +
                                    "for the panel without logging in, " +
                                    "then logs in once when it answers.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                RebootPhase.BACK -> Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Router is back after about " +
                                "${state.rebootElapsedSeconds}s.",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    OutlinedButton(onClick = onDismissRebootPhase) {
                        Text("Done")
                    }
                }
                RebootPhase.TIMEOUT -> Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "The panel did not answer within 3 minutes. " +
                            "The router may still be booting, or this " +
                            "phone may not have rejoined the home Wi-Fi " +
                            "(check Wi-Fi settings; mobile data cannot " +
                            "reach the router). The reboot was sent " +
                            "exactly once and was not resent.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = onDismissRebootPhase) {
                        Text("Dismiss")
                    }
                }
            }
        }
        if (actions == null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Checking which router actions this firmware exposes…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Reboot the router now?") },
            text = {
                Text(
                    "Internet and Wi-Fi will drop for about 1-2 " +
                        "minutes for everyone at home. Downloads, " +
                        "calls and games will be interrupted. Router " +
                        "settings are kept. FiberDeck sends the reboot " +
                        "once, waits for the panel to answer, and logs " +
                        "in again automatically.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirm = false
                    onReboot()
                }) { Text("Reboot now") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun LoginPasswordCard(
    state: UiState,
    busy: Boolean,
    onChangeLoginPassword: (String, String) -> Unit,
    onUpdateSavedProfilePassword: (String) -> Unit,
) {
    val actions = state.routerActions
    var oldPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var manualPassword by remember { mutableStateOf("") }
    var confirmChange by remember { mutableStateOf(false) }

    val problem = if (oldPassword.isEmpty() && newPassword.isEmpty() &&
        confirmPassword.isEmpty()
    ) {
        null
    } else {
        WifiControl.validateLoginPassword(oldPassword, newPassword, confirmPassword)
    }
    val canSubmit = actions?.loginPasswordAvailable == true && !busy &&
        oldPassword.isNotEmpty() && newPassword.isNotEmpty() &&
        confirmPassword.isNotEmpty() && problem == null

    SectionCard("Router login password") {
        Text(
            "Changes the password for ${state.username} on the router " +
                "panel. FiberDeck verifies the change by logging in " +
                "once with the new password, and only then updates " +
                "your saved profile automatically. Passwords are " +
                "never logged.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        when {
            actions == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Checking the modify-password page…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            !actions.loginPasswordAvailable -> Text(
                actions.loginPasswordReason
                    ?: "The modify-login-password page was not found on " +
                    "this firmware.",
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PasswordField(
                    value = oldPassword,
                    onValueChange = { oldPassword = it },
                    label = "Current password",
                )
                PasswordField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    label = "New password",
                )
                PasswordField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = "Confirm new password",
                )
                AnimatedVisibility(
                    visible = problem != null,
                    enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                    exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
                ) {
                    Text(
                        problem.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (newPassword.isNotEmpty() && newPassword.length < 8) {
                    Text(
                        "Short passwords are weak; 8+ characters with " +
                            "mixed types is safer. The panel may also " +
                            "reject weak passwords.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = { confirmChange = true },
                    enabled = canSubmit,
                ) {
                    if (state.busyAction == "loginPassword") {
                        CircularProgressIndicator(
                            Modifier.size(18.dp), strokeWidth = 2.5.dp,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Change login password")
                }
            }
        }

        AnimatedVisibility(
            visible = state.loginPasswordUnverified,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(220)) + shrinkVertically(tween(220)),
        ) {
            Column {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Update saved profile manually",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Only if you verified in the router panel that " +
                        "the new password works. This updates the " +
                        "encrypted profile on this phone; it does not " +
                        "change anything on the router.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                PasswordField(
                    value = manualPassword,
                    onValueChange = { manualPassword = it },
                    label = "Verified new password",
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onUpdateSavedProfilePassword(manualPassword)
                        manualPassword = ""
                    },
                    enabled = manualPassword.isNotEmpty(),
                ) { Text("Update saved profile") }
            }
        }
    }

    if (confirmChange) {
        AlertDialog(
            onDismissRequest = { confirmChange = false },
            title = { Text("Change router login password?") },
            text = {
                Text(
                    "The ${state.username} password on the router " +
                        "will change immediately. Anyone using the old " +
                        "password (panel, other apps) will need the " +
                        "new one. FiberDeck verifies with one login " +
                        "and updates your saved profile only if that " +
                        "login succeeds. Write the new password down " +
                        "somewhere safe first — FiberDeck cannot " +
                        "recover it for you.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmChange = false
                    onChangeLoginPassword(oldPassword, newPassword)
                    oldPassword = ""
                    newPassword = ""
                    confirmPassword = ""
                }) { Text("Change password") }
            },
            dismissButton = {
                TextButton(onClick = { confirmChange = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (visible) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) {
                        Icons.Rounded.VisibilityOff
                    } else {
                        Icons.Rounded.Visibility
                    },
                    contentDescription = if (visible) {
                        "Hide password"
                    } else {
                        "Show password"
                    },
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
