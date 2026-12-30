package org.cru.godtools.ui.dashboard.optinnotification

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import org.cru.godtools.base.CONFIG_UI_OPT_IN_NOTIFICATION_ENABLED
import org.cru.godtools.base.CONFIG_UI_OPT_IN_NOTIFICATION_PROMPT_LIMIT
import org.cru.godtools.base.CONFIG_UI_OPT_IN_NOTIFICATION_TIME_INTERVAL
import org.cru.godtools.base.Settings
import org.cru.godtools.base.Settings.Companion.FEATURE_OPT_IN_NOTIFICATION
import org.cru.godtools.base.Settings.Companion.FEATURE_TUTORIAL_ONBOARDING
import org.cru.godtools.ui.dashboard.DashboardActivity
import org.cru.godtools.ui.dashboard.DashboardViewModel
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.TIRAMISU])
class OptInNotificationControllerTest {
    private var isFeatureEnabled = true
    private var isOnboardingComplete = true
    private var isPermissionGranted = false
    private var isPermissionRequested = false
    private var promptCount = 0
    private var lastPrompted = LocalDate.ofEpochDay(0)

    private val activity: DashboardActivity = mockk {
        every { checkPermission(Manifest.permission.POST_NOTIFICATIONS, any(), any()) } answers {
            if (isPermissionGranted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }
        every { shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) } returns false
    }
    private val remoteConfig: FirebaseRemoteConfig = mockk {
        every { getBoolean(CONFIG_UI_OPT_IN_NOTIFICATION_ENABLED) } answers { isFeatureEnabled }
        every { getLong(CONFIG_UI_OPT_IN_NOTIFICATION_PROMPT_LIMIT) } returns 5
        every { getLong(CONFIG_UI_OPT_IN_NOTIFICATION_TIME_INTERVAL) } returns 41
    }
    private val settings: Settings = mockk(relaxUnitFun = true) {
        every { isFeatureDiscovered(FEATURE_TUTORIAL_ONBOARDING) } answers { isOnboardingComplete }
        every { isFeatureDiscovered(FEATURE_OPT_IN_NOTIFICATION) } answers { isPermissionRequested }
        every { getOptInNotificationPromptCount() } answers { promptCount }
        every { getLastPromptedOptInNotification() } answers { lastPrompted }
    }
    private val viewModel = DashboardViewModel()

    private fun assertPrompts(expected: Boolean) {
        val controller = OptInNotificationController(activity, viewModel, remoteConfig, settings)
        controller.init()
        controller.shouldPromptNotificationSheet()

        assertEquals(expected, viewModel.showOptInNotification.value)
        verify(exactly = if (expected) 1 else 0) { settings.recordOptInNotificationPrompt() }
    }

    @Test
    fun `shouldPromptNotificationSheet() - never prompted`() = assertPrompts(true)

    @Test
    fun `shouldPromptNotificationSheet() - feature disabled`() {
        isFeatureEnabled = false
        assertPrompts(false)
    }

    @Test
    fun `shouldPromptNotificationSheet() - onboarding incomplete`() {
        isOnboardingComplete = false
        assertPrompts(false)
    }

    @Test
    fun `shouldPromptNotificationSheet() - permission granted without using our prompt`() {
        isPermissionGranted = true
        assertPrompts(false)
    }

    @Test
    fun `shouldPromptNotificationSheet() - permission denied`() {
        isPermissionRequested = true
        assertPrompts(true)
        assertEquals(PermissionStatus.HARD_DENIED, viewModel.permissionStatus)
    }

    @Test
    fun `shouldPromptNotificationSheet() - prompt count below limit`() {
        promptCount = 4
        assertPrompts(true)
    }

    @Test
    fun `shouldPromptNotificationSheet() - prompt count at limit`() {
        promptCount = 5
        assertPrompts(false)
    }

    @Test
    fun `shouldPromptNotificationSheet() - time interval not elapsed`() {
        lastPrompted = LocalDate.now().minusDays(40)
        assertPrompts(false)
    }

    @Test
    fun `shouldPromptNotificationSheet() - time interval elapsed`() {
        lastPrompted = LocalDate.now().minusDays(41)
        assertPrompts(true)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2])
    fun `shouldPromptNotificationSheet() - before Android 13`() = assertPrompts(false)
}
