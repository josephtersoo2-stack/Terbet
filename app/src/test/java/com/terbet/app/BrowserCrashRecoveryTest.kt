package com.terbet.app

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.browser.GeckoBridgeManager
import com.terbet.core.browser.GeckoRuntimeProvider
import com.terbet.core.browser.TabManager
import com.terbet.core.designsystem.TerBetTheme
import com.terbet.core.diagnostics.AppCrashReporter
import com.terbet.feature.diagnostics.BrowserRecoveryCard
import com.terbet.feature.diagnostics.DiagnosticsRecoveryScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserCrashRecoveryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppCrashReporter.clearAll(context)
    }

    @After
    fun tearDown() {
        AppCrashReporter.clearAll(context)
    }

    @Test
    fun `crash reporter persists reloads acknowledges and formats shareable report`() {
        val boom = IllegalStateException("Test GeckoView runtime failure")
        val recorded = AppCrashReporter.recordThrowable(
            origin = AppCrashReporter.ORIGIN_GECKO_RUNTIME,
            throwable = boom,
            summaryPrefix = "Browser init failed",
            context = context
        )
        assertFalse(recorded.acknowledged)
        assertTrue(recorded.formatShareableReport().contains("Browser init failed"))
        assertTrue(recorded.formatShareableReport().contains("IllegalStateException"))

        // Reload from disk simulates next app launch
        AppCrashReporter.reloadFromDisk(context)
        val reloaded = AppCrashReporter.latestReport.value
        assertNotNull(reloaded)
        assertEquals(AppCrashReporter.ORIGIN_GECKO_RUNTIME, reloaded!!.origin)
        assertFalse(reloaded.acknowledged)

        AppCrashReporter.acknowledgeCurrent(context)
        AppCrashReporter.reloadFromDisk(context)
        assertTrue(AppCrashReporter.latestReport.value?.acknowledged == true)

        AppCrashReporter.clearAll(context)
        assertNull(AppCrashReporter.latestReport.value)
    }

    @Test
    fun `gecko runtime provider blocks off-thread creation and records error safely`() {
        val provider = GeckoRuntimeProvider(context, GeckoBridgeManager())
        val executor = Executors.newSingleThreadExecutor()
        val resultRef = AtomicReference<Result<*>>()
        try {
            executor.submit {
                resultRef.set(provider.getOrCreateRuntimeSafe())
            }.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        val res = resultRef.get()
        assertNotNull(res)
        assertTrue("Off-thread GeckoRuntime init must fail safely", res.isFailure)
        assertNotNull(provider.runtimeError.value)
        assertEquals(AppCrashReporter.ORIGIN_GECKO_RUNTIME, AppCrashReporter.latestReport.value?.origin)
    }

    @Test
    fun `tab manager off-thread update never throws or creates runtime eagerly`() {
        val bridge = GeckoBridgeManager()
        val provider = GeckoRuntimeProvider(context, bridge)
        val tabManager = TabManager(provider, bridge)

        val executor = Executors.newSingleThreadExecutor()
        val errRef = AtomicReference<Throwable?>()
        try {
            executor.submit {
                runCatching {
                    tabManager.updateActiveAndScoutTabs("tab_1", listOf("tab_1", "tab_2"))
                }.onFailure { errRef.set(it) }
            }.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        assertNull("Off-thread updateActiveAndScoutTabs must never throw", errRef.get())
        assertTrue(tabManager.getOpenTabIds().isEmpty())
        assertNull(AppCrashReporter.latestReport.value)
    }

    @Test
    fun `tab manager safe session creation blocks off-thread call and publishes browserError`() {
        val bridge = GeckoBridgeManager()
        val provider = GeckoRuntimeProvider(context, bridge)
        val tabManager = TabManager(provider, bridge)

        val executor = Executors.newSingleThreadExecutor()
        val sessionRef = AtomicReference<Any?>(Unit)
        try {
            executor.submit {
                sessionRef.set(tabManager.getOrCreateSessionSafe("tab_fb", "https://www.football.com/ng/games"))
            }.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        assertNull("Off-thread session creation must return null safely", sessionRef.get())
        assertNotNull(tabManager.browserError.value)
        assertEquals(AppCrashReporter.ORIGIN_GECKO_SESSION, AppCrashReporter.latestReport.value?.origin)
    }

    @Test
    fun `diagnostics recovery screen displays trace copies report and triggers actions`() {
        val report = AppCrashReporter.recordThrowable(
            origin = AppCrashReporter.ORIGIN_GECKO_RUNTIME,
            throwable = UnsatisfiedLinkError("libxul.so load failed"),
            summaryPrefix = "Native browser library error",
            context = context
        )
        var keptPaused = false
        var clearedTabs = false
        var clearedLog = false

        composeTestRule.setContent {
            TerBetTheme {
                DiagnosticsRecoveryScreen(
                    report = report,
                    savedTabCount = 2,
                    onDismissKeepTabsPaused = { keptPaused = true },
                    onClearTabsAndOpenDashboard = { clearedTabs = true },
                    onClearReport = { clearedLog = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("diagnostics_recovery_screen").assertIsDisplayed()
        composeTestRule.onNodeWithText("java.lang.UnsatisfiedLinkError").assertIsDisplayed()

        composeTestRule.onNodeWithTag("diagnostics_copy_report_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copiedText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(copiedText.contains("UnsatisfiedLinkError"))
        assertTrue(copiedText.contains("libxul.so load failed"))

        composeTestRule.onNodeWithTag("diagnostics_open_dashboard_safe_button").performScrollTo().performClick()
        assertTrue(keptPaused)

        composeTestRule.onNodeWithTag("diagnostics_clear_tabs_button").performScrollTo().performClick()
        assertTrue(clearedTabs)

        composeTestRule.onNodeWithTag("diagnostics_clear_report_button").performScrollTo().performClick()
        assertTrue(clearedLog)
    }

    @Test
    fun `browser recovery card handles retry view log and close tab callbacks`() {
        var retried = false
        var viewedLog = false
        var closedTab = false

        composeTestRule.setContent {
            TerBetTheme {
                BrowserRecoveryCard(
                    errorMessage = "Browser engine failed to start",
                    onRetry = { retried = true },
                    onViewCrashLog = { viewedLog = true },
                    onCloseProblemTab = { closedTab = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("browser_recovery_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("browser_recovery_retry_button").performClick()
        composeTestRule.onNodeWithTag("browser_recovery_view_log_button").performClick()
        composeTestRule.onNodeWithTag("browser_recovery_close_tab_button").performClick()

        assertTrue(retried)
        assertTrue(viewedLog)
        assertTrue(closedTab)
    }
}
