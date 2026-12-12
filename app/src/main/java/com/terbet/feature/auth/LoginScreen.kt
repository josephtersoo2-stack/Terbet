package com.terbet.feature.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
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
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetBrandLogo
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens

private enum class AuthFormMode {
    SIGN_IN,
    REGISTER
}

@Composable
fun LoginScreen(
    isLoading: Boolean,
    errorMessage: String?,
    deviceLimitMessage: String?,
    serverBaseUrl: String,
    initialRegisterMode: Boolean = false,
    onBackToHomepage: (() -> Unit)? = null,
    onSignIn: (identifier: String, password: String) -> Unit,
    onRegister: (username: String, email: String, password: String, phoneNumber: String) -> Unit = { _, _, _, _ -> },
    onClearError: () -> Unit = {},
    onRetryAfterDeviceLimit: () -> Unit,
    onUpdateServerUrl: (String) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val focusManager = LocalFocusManager.current

    var authMode by remember(initialRegisterMode) {
        mutableStateOf(if (initialRegisterMode) AuthFormMode.REGISTER else AuthFormMode.SIGN_IN)
    }

    if (onBackToHomepage != null && deviceLimitMessage == null) {
        BackHandler(enabled = !isLoading) {
            onClearError()
            onBackToHomepage()
        }
    }

    // Sign-in form state
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    // Registration form state
    var regUsername by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var regPhone by remember { mutableStateOf("") }
    var regPassword by remember { mutableStateOf("") }
    var regConfirmPassword by remember { mutableStateOf("") }
    var regPasswordVisible by remember { mutableStateOf(false) }

    // Optional server endpoint state
    var showServerField by remember { mutableStateOf(false) }
    var editedServerUrl by remember(serverBaseUrl) { mutableStateOf(serverBaseUrl) }

    val signInLabel = stringResource(id = R.string.auth_mode_sign_in)
    val registerLabel = stringResource(id = R.string.auth_mode_register)

    val passwordsMismatch = regConfirmPassword.isNotEmpty() && regPassword != regConfirmPassword
    val isRegisterFormValid = regUsername.trim().length >= 3 &&
        regEmail.trim().contains("@") &&
        regEmail.trim().contains(".") &&
        regPassword.length >= 8 &&
        regPassword == regConfirmPassword

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 20.dp),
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
            if (onBackToHomepage != null && deviceLimitMessage == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    TextButton(
                        onClick = {
                            onClearError()
                            onBackToHomepage()
                        },
                        enabled = !isLoading,
                        modifier = Modifier.testTag("login_back_to_homepage")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(id = R.string.cd_navigate_back),
                            tint = ext.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(id = R.string.homepage_back_button),
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.textSecondary
                        )
                    }
                }
            }

            TerBetBrandLogo(size = 64.dp)

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(
                        id = if (authMode == AuthFormMode.SIGN_IN) R.string.login_title else R.string.register_title
                    ),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = ext.textPrimary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = stringResource(
                        id = if (authMode == AuthFormMode.SIGN_IN) R.string.login_subtitle else R.string.register_subtitle
                    ),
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
                SegmentedSelector(
                    options = listOf(AuthFormMode.SIGN_IN, AuthFormMode.REGISTER),
                    selected = authMode,
                    labelProvider = { mode ->
                        if (mode == AuthFormMode.SIGN_IN) signInLabel else registerLabel
                    },
                    onSelect = { selectedMode ->
                        if (!isLoading && selectedMode != authMode) {
                            authMode = selectedMode
                            onClearError()
                        }
                    },
                    testTagPrefix = "auth_mode"
                )

                TerBetCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(if (authMode == AuthFormMode.SIGN_IN) "login_form_card" else "register_form_card"),
                    contentPadding = PaddingValues(18.dp)
                ) {
                    AnimatedContent(
                        targetState = authMode,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(140))
                        },
                        label = "auth_form_transition"
                    ) { mode ->
                        if (mode == AuthFormMode.SIGN_IN) {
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

                                AuthErrorBanner(errorMessage = errorMessage)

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
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedTextField(
                                    value = regUsername,
                                    onValueChange = { regUsername = it },
                                    label = { Text(stringResource(id = R.string.register_username_label)) },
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
                                        keyboardType = KeyboardType.Ascii,
                                        imeAction = ImeAction.Next
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("login_register_username_input")
                                )

                                OutlinedTextField(
                                    value = regEmail,
                                    onValueChange = { regEmail = it },
                                    label = { Text(stringResource(id = R.string.register_email_label)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Email,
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
                                        .testTag("login_register_email_input")
                                )

                                OutlinedTextField(
                                    value = regPhone,
                                    onValueChange = { regPhone = it },
                                    label = { Text(stringResource(id = R.string.register_phone_label)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Phone,
                                            contentDescription = null,
                                            tint = ext.textSecondary
                                        )
                                    },
                                    singleLine = true,
                                    enabled = !isLoading,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Phone,
                                        imeAction = ImeAction.Next
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("login_register_phone_input")
                                )

                                OutlinedTextField(
                                    value = regPassword,
                                    onValueChange = { regPassword = it },
                                    label = { Text(stringResource(id = R.string.login_password_label)) },
                                    supportingText = {
                                        Text(
                                            text = stringResource(id = R.string.register_password_hint),
                                            color = ext.textSecondary
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = null,
                                            tint = ext.textSecondary
                                        )
                                    },
                                    trailingIcon = {
                                        IconButton(
                                            onClick = { regPasswordVisible = !regPasswordVisible },
                                            modifier = Modifier.testTag("register_password_visibility_toggle")
                                        ) {
                                            Icon(
                                                imageVector = if (regPasswordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                                contentDescription = if (regPasswordVisible) "Hide password" else "Show password",
                                                tint = ext.textSecondary
                                            )
                                        }
                                    },
                                    visualTransformation = if (regPasswordVisible) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    singleLine = true,
                                    enabled = !isLoading,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Next
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("login_register_password_input")
                                )

                                OutlinedTextField(
                                    value = regConfirmPassword,
                                    onValueChange = { regConfirmPassword = it },
                                    label = { Text(stringResource(id = R.string.register_confirm_password_label)) },
                                    isError = passwordsMismatch,
                                    supportingText = if (passwordsMismatch) {
                                        {
                                            Text(
                                                text = stringResource(id = R.string.register_password_mismatch),
                                                color = ext.dangerCrimson
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = null,
                                            tint = ext.textSecondary
                                        )
                                    },
                                    visualTransformation = if (regPasswordVisible) {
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
                                            if (!isLoading && isRegisterFormValid) {
                                                onRegister(regUsername, regEmail, regPassword, regPhone)
                                            }
                                        }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("login_register_confirm_password_input")
                                )

                                AuthErrorBanner(errorMessage = errorMessage)

                                Button(
                                    onClick = {
                                        focusManager.clearFocus()
                                        onRegister(regUsername, regEmail, regPassword, regPhone)
                                    },
                                    enabled = !isLoading && isRegisterFormValid,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ext.profitEmerald,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("register_submit_button")
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = stringResource(id = R.string.register_creating_account),
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                    } else {
                                        Text(
                                            text = stringResource(id = R.string.register_cta),
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Device binding / trial notice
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
                    text = stringResource(
                        id = if (authMode == AuthFormMode.SIGN_IN) {
                            R.string.login_device_binding_notice
                        } else {
                            R.string.register_trial_notice
                        }
                    ),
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

@Composable
private fun AuthErrorBanner(errorMessage: String?) {
    if (errorMessage.isNullOrBlank()) return
    val ext = TerBetThemeTokens.colors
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
