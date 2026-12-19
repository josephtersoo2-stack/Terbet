package com.terbet.feature.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.diagnostics.CrashReport
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsRecoveryScreen(
    report: CrashReport?,
    savedTabCount: Int,
    onDismissKeepTabsPaused: () -> Unit,
    onClearTabsAndOpenDashboard: () -> Unit,
    onClearReport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = TerBetThemeTokens.colors
    val context = LocalContext.current
    var copiedNotice by remember { mutableStateOf(false) }

    BackHandler(onBack = onDismissKeepTabsPaused)

    LaunchedEffect(copiedNotice) {
        if (copiedNotice) {
            delay(2500L)
            copiedNotice = false
        }
    }

    val shareableText = remember(report) {
        report?.formatShareableReport() ?: "No crash report recorded yet."
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .testTag("diagnostics_recovery_screen"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(ext.dangerCrimson.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (report != null) Icons.Filled.Warning else Icons.Filled.BugReport,
                    contentDescription = stringResource(R.string.cd_crash_diagnostics_icon),
                    tint = if (report != null) ext.dangerCrimson else ext.profitEmerald,
                    modifier = Modifier.size(26.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.diagnostics_title),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = ext.textPrimary
                )
                Text(
                    text = stringResource(R.string.diagnostics_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary
                )
            }
        }

        if (report == null) {
            TerBetCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(18.dp)
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_empty_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = ext.textPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.diagnostics_empty_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary
                )
            }
        } else {
            // Error Summary Card
            TerBetCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(16.dp)
            ) {
                val pageLabel = when (report.pageSizeBytes) {
                    16384L -> "16 KB page"
                    4096L -> "4 KB page"
                    in 1L..Long.MAX_VALUE -> "${report.pageSizeBytes} B page"
                    else -> "Page unknown"
                }
                val timeLabel = remember(report.timestampMs) {
                    SimpleDateFormat("MMM dd, HH:mm:ss", Locale.getDefault())
                        .format(Date(report.timestampMs))
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(text = report.origin, tone = PillTone.CRIMSON)
                    StatusPill(text = "v${report.appVersion} (b${report.versionCode})", tone = PillTone.NEUTRAL)
                    StatusPill(text = "API ${report.sdkInt}", tone = PillTone.NEUTRAL)
                    StatusPill(text = pageLabel, tone = PillTone.AMBER)
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = report.exceptionClass,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    ),
                    color = ext.dangerCrimson
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = report.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "${report.manufacturer} ${report.model} • Android ${report.androidRelease} • ${report.supportedAbis} • $timeLabel",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = ext.textSecondary
                )
            }

            // Copyable Stack Trace Box
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = ext.surfaceInput,
                border = BorderStroke(1.dp, ext.borderSubtle)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_trace_header),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = ext.textSecondary
                        )
                        AnimatedVisibility(
                            visible = copiedNotice,
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = ext.profitEmerald,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.diagnostics_copied),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = ext.profitEmerald
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 300.dp)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .testTag("diagnostics_trace_text")
                    ) {
                        Text(
                            text = shareableText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                fontFeatureSettings = "tnum"
                            ),
                            color = ext.textPrimary
                        )
                    }
                }
            }

            // Copy Full Report CTA
            Button(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("TerBet Crash Report", shareableText))
                    copiedNotice = true
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.profitEmerald,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("diagnostics_copy_report_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.diagnostics_copy_report),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        // Safe Recovery Actions
        OutlinedButton(
            onClick = onDismissKeepTabsPaused,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, ext.borderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("diagnostics_open_dashboard_safe_button")
        ) {
            Icon(
                imageVector = Icons.Filled.Home,
                contentDescription = null,
                tint = ext.textPrimary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.diagnostics_keep_paused_cta),
                style = MaterialTheme.typography.labelLarge,
                color = ext.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (savedTabCount > 0) {
            OutlinedButton(
                onClick = onClearTabsAndOpenDashboard,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("diagnostics_clear_tabs_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteSweep,
                    contentDescription = null,
                    tint = ext.dangerCrimson,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.diagnostics_clear_tabs_cta, savedTabCount),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = ext.dangerCrimson,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (report != null) {
            TextButton(
                onClick = onClearReport,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp)
                    .testTag("diagnostics_clear_report_button")
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_clear_log),
                    style = MaterialTheme.typography.labelLarge,
                    color = ext.textSecondary
                )
            }
        }
    }
}

@Composable
fun BrowserRecoveryCard(
    errorMessage: String,
    onRetry: () -> Unit,
    onViewCrashLog: () -> Unit,
    onCloseProblemTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = TerBetThemeTokens.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        TerBetCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("browser_recovery_card"),
            contentPadding = PaddingValues(18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(ext.dangerCrimson.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = stringResource(R.string.cd_crash_diagnostics_icon),
                        tint = ext.dangerCrimson,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Text(
                    text = stringResource(R.string.browser_recovery_title),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = ext.textPrimary
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = ext.textSecondary
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.profitEmerald,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("browser_recovery_retry_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.browser_recovery_retry),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onViewCrashLog,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.borderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("browser_recovery_view_log_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.BugReport,
                    contentDescription = null,
                    tint = ext.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.browser_recovery_view_log),
                    style = MaterialTheme.typography.labelLarge,
                    color = ext.textPrimary
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            TextButton(
                onClick = onCloseProblemTab,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp)
                    .testTag("browser_recovery_close_tab_button")
            ) {
                Text(
                    text = stringResource(R.string.browser_recovery_close_tab),
                    style = MaterialTheme.typography.labelLarge,
                    color = ext.dangerCrimson
                )
            }
        }
    }
}
