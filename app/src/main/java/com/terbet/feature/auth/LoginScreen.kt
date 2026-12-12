package com.terbet.feature.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhonelinkLock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetBrandLogo
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens

@Composable
fun LoginScreen(
    isLoading: Boolean,
    errorMessage: String?,
    deviceLimitMessage: String?,
    serverBaseUrl: String,
    onSignIn: (identifier: String, password: String) -> Unit,
    onRetryAfterDeviceLimit: () -> Unit,
    onUpdateServerUrl: (String) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val focusManager = LocalFocusManager.current

    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var showServerField by remember { mutableStateOf(false) }
    var editedServerUrl by remember(serverBaseUrl) { mutableStateOf(serverBaseUrl) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            TerBetBrandLogo(size = 64.dp)

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(id = R.string.login_title),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = ext.textPrimary
                )
                Text(
                    text = stringResource(id = R.string.login_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary,
                    textAlign = TextAlign.Center
                )
            }

            if (deviceLimitMessage != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_device_limit_card"),
                    shape = RoundedCornerShape(16.dp),
                    color = ext.dangerCrimson.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.65f))
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PhonelinkLock,
                            contentDescription = stringResource(id = R.string.cd_device_limit),
                            tint = ext.dangerCrimson,
                            modifier = Modifier.size(38.dp)
                        )
                        StatusPill(
                            text = "DEVICE_LIMIT_REACHED",
                            tone = PillTone.CRIMSON
                        )
                        Text(
                            text = deviceLimitMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textPrimary,
                            textAlign = TextAlign.Center
                        )
                        OutlinedButton(
                            onClick = onRetryAfterDeviceLimit,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("login_device_limit_retry_button")
                        ) {
                            Text("Back to Sign In", color = ext.textPrimary)
                        }
                    }
                }
            } else {
                TerBetCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_form_card"),
                    contentPadding = PaddingValues(18.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = identifier,
                            onValueChange = { identifier = it },
                            label = { Text(stringResource(id = R.string.login_identifier_label)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = ext.textSecondary
                                )
                            },
                            singleLine = true,
                            enabled = !isLoading,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("login_identifier_input")
                        )

                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text(stringResource(id = R.string.login_password_label)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = ext.textSecondary
                                )
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.testTag("login_password_visibility_toggle")
                                ) {
                                    Icon(
                                        imageVector = if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                        tint = ext.textSecondary
                                    )
                                }
                            },
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            singleLine = true,
                            enabled = !isLoading,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    focusManager.clearFocus()
                                    if (!isLoading && identifier.isNotBlank() && password.isNotEmpty()) {
                                        onSignIn(identifier, password)
                                    }
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("login_password_input")
                        )

                        if (!errorMessage.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ext.dangerCrimson.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("login_error_banner")
                            ) {
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.dangerCrimson,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        }

                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                onSignIn(identifier, password)
                            },
                            enabled = !isLoading && identifier.isNotBlank() && password.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.profitEmerald,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("login_submit_button")
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(id = R.string.login_signing_in),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            } else {
                                Text(
                                    text = stringResource(id = R.string.login_cta),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                    }
                }
            }

            // Device binding & Keystore notice
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = ext.profitEmerald,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(id = R.string.login_device_binding_notice),
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary,
                    textAlign = TextAlign.Center
                )
            }

            // Optional collapsible API endpoint override for custom deployments
            TextButton(
                onClick = { showServerField = !showServerField },
                modifier = Modifier.testTag("login_toggle_server_url")
            ) {
                Text(
                    text = if (showServerField) "Hide Server Endpoint" else "Server: ${serverBaseUrl.removePrefix("https://").trimEnd('/')}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.textSecondary
                )
            }

            if (showServerField) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = editedServerUrl,
                        onValueChange = { editedServerUrl = it },
                        label = { Text("TerBet HTTPS API Endpoint") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_server_url_input")
                    )
                    OutlinedButton(
                        onClick = {
                            onUpdateServerUrl(editedServerUrl)
                            showServerField = false
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .align(Alignment.End)
                            .testTag("login_save_server_url_button")
                    ) {
                        Text("Save Endpoint")
                    }
                }
            }
        }
    }
}
