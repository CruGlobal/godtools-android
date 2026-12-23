package org.cru.godtools.ui.dashboard.lessons

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withCompositionLocal
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.Turbine
import com.slack.circuit.backstack.SaveableBackStack
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.NavigableCircuitContent
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.test.FakeNavigator
import com.slack.circuit.test.test
import com.slack.circuitx.android.IntentScreen
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyAll
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.ccci.gto.android.common.androidx.compose.ui.platform.AndroidUiDispatcherUtil
import org.ccci.gto.android.common.sync.SyncTaskRegistry
import org.ccci.gto.android.common.sync.SyncTracker
import org.ccci.gto.android.common.util.content.equalsIntent
import org.ccci.gto.support.turbine.awaitItemMatching
import org.cru.godtools.analytics.model.OpenAnalyticsActionEvent
import org.cru.godtools.analytics.model.OpenAnalyticsActionEvent.Companion.ACTION_OPEN_LESSON
import org.cru.godtools.analytics.model.OpenAnalyticsActionEvent.Companion.SOURCE_FEATURED
import org.cru.godtools.analytics.model.OpenAnalyticsActionEvent.Companion.SOURCE_LESSONS
import org.cru.godtools.base.Settings
import org.cru.godtools.base.ui.circuit.screen.dashboard.page.LessonsScreen
import org.cru.godtools.db.repository.LanguagesRepository
import org.cru.godtools.db.repository.ToolsRepository
import org.cru.godtools.db.repository.TranslationsRepository
import org.cru.godtools.model.Language
import org.cru.godtools.model.Tool
import org.cru.godtools.model.Translation
import org.cru.godtools.model.randomTool
import org.cru.godtools.model.randomTranslation
import org.cru.godtools.sync.GodToolsSyncService
import org.cru.godtools.ui.dashboard.filters.FilterMenu
import org.cru.godtools.ui.dashboard.lessons.LessonsPresenter.UiEvent
import org.cru.godtools.ui.dashboard.lessons.LessonsPresenter.UiState
import org.cru.godtools.ui.dashboard.personalization.LocalDashboardPersonalizationState
import org.cru.godtools.ui.dashboard.personalization.rememberDashboardPersonalizationState
import org.cru.godtools.ui.tools.FakeToolCardPresenter
import org.cru.godtools.ui.tools.ToolCardPresenter.ToolCardEvent
import org.cru.godtools.util.createToolIntent
import org.greenrobot.eventbus.EventBus
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class LessonsPresenterTest {
    private val appLangFlow = MutableStateFlow(Locale.ENGLISH)
    private val countryFlow = MutableStateFlow<String?>("US")
    private val lessonsFlow = MutableStateFlow(emptyList<Tool>())
    private val enLessonsFlow = MutableStateFlow(emptyList<Tool>())
    private val featuredLessonsFlow = MutableStateFlow(emptyList<Tool>())
    private val languagesFlow = MutableStateFlow(emptyList<Language>())
    private val translationsFlow = MutableStateFlow(emptyList<Translation>())
    private val toolOrderSync = Channel<Boolean>()
    private var isPersonalizationEnabled = true

    private val testScope = TestScope()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val eventBus: EventBus = mockk(relaxUnitFun = true)
    private val languagesRepository: LanguagesRepository = mockk {
        every { findLanguageFlow(any()) } answers { flowOf(Language(firstArg())) }
        every { getLanguagesFlow() } returns languagesFlow
    }
    private val selectedLessonsLocale = MutableStateFlow<Locale?>(null)
    private val selectedPersonalizedLessonsLocale = MutableStateFlow<Locale?>(null)
    private val settings: Settings = mockk {
        every { appLanguage } answers { appLangFlow.value }
        every { appLanguageFlow } returns appLangFlow
        every { getCountrySettingFlow() } returns countryFlow
        every { getDashboardLessonsFilterLocaleFlow() } returns selectedLessonsLocale
        every { getDashboardPersonalizedLessonsFilterLocaleFlow() } returns selectedPersonalizedLessonsLocale
        coEvery { updateDashboardLessonsFilterLocale(any()) } answers { selectedLessonsLocale.value = firstArg() }
        coEvery { updateDashboardPersonalizedLessonsFilterLocale(any()) } answers {
            selectedPersonalizedLessonsLocale.value = firstArg()
        }
    }
    private val syncService: GodToolsSyncService = mockk {
        coEvery { syncToolOrder(any(), any(), any()) } coAnswers { toolOrderSync.receive() }
        coEvery { syncFeaturedTools(any(), any(), any()) } returns true
    }
    private val syncTaskRegistry = SyncTaskRegistry(SyncTracker(testScope.backgroundScope))
    private val lessonsFlowProducer: LessonsFlowProducer = mockk {
        every { getFlow(any(), any()) } returns flowOf(emptyList())
        every { getFlow(any(), Locale.ENGLISH) } returns enLessonsFlow
        every { getFeaturedFlow(any()) } returns featuredLessonsFlow
    }
    private val toolsRepository: ToolsRepository = mockk {
        every { getLessonsFlow() } returns lessonsFlow
    }
    private val translationsRepository: TranslationsRepository = mockk {
        every { getTranslationsFlowForTools(any()) } returns translationsFlow
    }

    private val backStack = SaveableBackStack(LessonsScreen)
    @OptIn(InternalCircuitApi::class)
    private val circuitContext = CircuitContext(null).apply { putTag(syncTaskRegistry) }
    private val navigator = FakeNavigator(backStack)

    private val lessonsPresenter = LessonsPresenter(
        context = context,
        eventBus = eventBus,
        languagesRepository = languagesRepository,
        lessonsFlowProducer = lessonsFlowProducer,
        settings = settings,
        syncService = syncService,
        toolCardPresenter = FakeToolCardPresenter(),
        toolsRepository = toolsRepository,
        translationsRepository = translationsRepository,
        ioDispatcher = UnconfinedTestDispatcher(testScope.testScheduler),
        circuitContext = circuitContext,
        navigator = navigator,
    )

    // the page presenters read the personalization state that is normally provided by the dashboard
    private val presenter = object : Presenter<UiState> {
        @Composable
        override fun present(): UiState {
            val personalization = rememberDashboardPersonalizationState { isPersonalizationEnabled }
            return withCompositionLocal(LocalDashboardPersonalizationState provides personalization) {
                lessonsPresenter.present()
            }
        }
    }

    // region StateRestorationTester Support
    @get:Rule
    val composeTestRule = createComposeRule()

    private val stateRestorationTester = StateRestorationTester(composeTestRule)

    // This logic is based on the Sample AnsweringNavigatorTest in the circuit library.
    // see: https://github.com/slackhq/circuit/blob/main/circuit-foundation/src/jvmTest/kotlin/com/slack/circuit/foundation/AnsweringNavigatorTest.kt
    private fun testPresenterWithStateRestoration(): ReceiveTurbine<UiState> {
        val presenterState = Turbine<UiState>()

        val circuit = Circuit.Builder()
            .addPresenter<LessonsScreen, UiState> { _, _, _ -> presenter }
            .addUi<LessonsScreen, UiState> { state, _ -> SideEffect { presenterState.add(state) } }
            .build()

        stateRestorationTester.setContent {
            CircuitCompositionLocals(circuit) {
                NavigableCircuitContent(navigator, backStack = backStack)
            }
        }
        composeTestRule.waitForIdle()

        return presenterState
    }

    private suspend fun <T> ReceiveTurbine<T>.test(validate: suspend ReceiveTurbine<T>.() -> Unit) = validate()
    // endregion StateRestorationTester Support

    @AfterTest
    fun cleanup() {
        AndroidUiDispatcherUtil.runScheduledDispatches()

        navigator.assertGoToIsEmpty()
        navigator.assertPopIsEmpty()
        navigator.assertResetRootIsEmpty()
    }

    // region State.mode
    @Test
    fun `State - mode - personalization disabled`() = testScope.runTest {
        isPersonalizationEnabled = false
        presenter.test {
            assertEquals(UiState.Mode.ALL_LESSONS, expectMostRecentItem().mode)
        }
    }

    @Test
    fun `State - mode - personalization enabled`() = testScope.runTest {
        presenter.test {
            val state = awaitItemMatching { it.dataLoaded }
            assertEquals(UiState.Mode.PERSONALIZATION, state.mode)

            state.eventSink(UiEvent.ChangeMode(UiState.Mode.ALL_LESSONS))
            assertEquals(UiState.Mode.ALL_LESSONS, awaitItem().mode)
        }
    }

    @Test
    fun `State - mode - persisted through state save & restore`() = testScope.runTest {
        testPresenterWithStateRestoration().test {
            val state = expectMostRecentItem()
            assertEquals(UiState.Mode.PERSONALIZATION, state.mode)
            state.eventSink(UiEvent.ChangeMode(UiState.Mode.ALL_LESSONS))
            composeTestRule.waitForIdle()
            assertEquals(UiState.Mode.ALL_LESSONS, expectMostRecentItem().mode)

            stateRestorationTester.emulateSavedInstanceStateRestore()
            assertEquals(UiState.Mode.ALL_LESSONS, awaitItem().mode)
        }
    }
    // endregion State.mode

    // region State.languageFilter.selectedItem
    @Test
    fun `State - languageFilter - selectedItem - default to app language`() = testScope.runTest {
        presenter.test {
            assertEquals(appLangFlow.value, expectMostRecentItem().languageFilter.selectedItem?.code)
        }
    }

    @Test
    fun `State - languageFilter - selectedItem - follows app language when no selection made`() = testScope.runTest {
        presenter.test {
            assertEquals(Locale.ENGLISH, expectMostRecentItem().languageFilter.selectedItem?.code)

            appLangFlow.value = Locale.GERMAN
            assertEquals(Locale.GERMAN, expectMostRecentItem().languageFilter.selectedItem?.code)
        }
    }

    @Test
    fun `State - languageFilter - selectedItem - keeps user selection when app language changes`() = testScope.runTest {
        presenter.test {
            assertNotNull(expectMostRecentItem().languageFilter) {
                assertEquals(Locale.ENGLISH, it.selectedItem?.code)
                it.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
            }
            val state = expectMostRecentItem()
            assertEquals(Locale.FRENCH, state.languageFilter.selectedItem?.code)

            appLangFlow.value = Locale.GERMAN
            expectNoEvents()
        }
    }

    @Test
    fun `State - languageFilter - selectedItem - persisted through state save & restore`() = testScope.runTest {
        testPresenterWithStateRestoration().test {
            assertNotNull(expectMostRecentItem().languageFilter) {
                assertEquals(Locale.ENGLISH, it.selectedItem?.code)
                it.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
            }
            AndroidUiDispatcherUtil.runScheduledDispatches()
            composeTestRule.waitForIdle()
            assertEquals(Locale.FRENCH, expectMostRecentItem().languageFilter.selectedItem?.code)

            stateRestorationTester.emulateSavedInstanceStateRestore()
            AndroidUiDispatcherUtil.runScheduledDispatches()
            composeTestRule.waitForIdle()
            assertEquals(Locale.FRENCH, expectMostRecentItem().languageFilter.selectedItem?.code)
        }
    }
    // endregion State.languageFilter.selectedItem

    // region State.languageFilter.items
    @Test
    fun `State - languageFilter - items`() = testScope.runTest {
        lessonsFlow.value = listOf(randomTool("lesson", isHidden = false))
        languagesFlow.value = listOf(
            Language(Locale.ENGLISH),
            Language(Locale.FRENCH)
        )
        translationsFlow.value = listOf(
            randomTranslation("lesson", languageCode = Locale.ENGLISH),
            randomTranslation("lesson", languageCode = Locale.FRENCH),
        )

        presenter.test {
            assertEquals(languagesFlow.value, expectMostRecentItem().languageFilter.items.map { it.item })
        }
    }

    @Test
    fun `State - languageFilter - items - Sorted by app language display name`() = testScope.runTest {
        lessonsFlow.value = listOf(randomTool("lesson", isHidden = false))
        languagesFlow.value = listOf(
            Language(Locale("es")),
            Language(Locale.FRENCH),
        )
        translationsFlow.value = listOf(
            randomTranslation("lesson", languageCode = Locale("es")),
            randomTranslation("lesson", languageCode = Locale.FRENCH),
        )

        presenter.test {
            assertEquals(
                listOf(Language(Locale.FRENCH), Language(Locale("es"))),
                expectMostRecentItem().languageFilter.items.map { it.item }
            )
        }
    }

    @Test
    fun `State - languageFilter - items - Include languages with at least 1 translation`() = testScope.runTest {
        lessonsFlow.value = listOf(randomTool("lesson", isHidden = false))
        languagesFlow.value = listOf(
            Language(Locale.ENGLISH),
            Language(Locale.FRENCH)
        )
        translationsFlow.value = listOf(randomTranslation("lesson", languageCode = Locale.ENGLISH))

        presenter.test {
            assertEquals(listOf(Language(Locale.ENGLISH)), expectMostRecentItem().languageFilter.items.map { it.item })
        }
    }

    @Test
    fun `State - languageFilter - items - filtered by query`() = testScope.runTest {
        lessonsFlow.value = listOf(randomTool("lesson", isHidden = false))
        languagesFlow.value = listOf(
            Language(Locale.ENGLISH),
            Language(Locale.FRENCH)
        )
        translationsFlow.value = listOf(
            randomTranslation("lesson", languageCode = Locale.ENGLISH),
            randomTranslation("lesson", languageCode = Locale.FRENCH),
        )

        presenter.test {
            awaitItem().languageFilter.query.value = "english"

            assertEquals(listOf(Language(Locale.ENGLISH)), expectMostRecentItem().languageFilter.items.map { it.item })
        }
    }

    @Test
    fun `State - languageFilter - items - include count of lessons per language`() = testScope.runTest {
        lessonsFlow.value = listOf(randomTool("lesson", isHidden = false), randomTool("lesson2", isHidden = false))
        languagesFlow.value = listOf(
            Language(Locale.ENGLISH),
            Language(Locale.FRENCH)
        )
        translationsFlow.value = listOf(
            randomTranslation("lesson", languageCode = Locale.ENGLISH),
            randomTranslation("lesson2", languageCode = Locale.ENGLISH),
            randomTranslation("lesson", languageCode = Locale.FRENCH),

            // duplicates that should be ignored when counting
            randomTranslation("lesson", languageCode = Locale.ENGLISH),
            randomTranslation("lesson2", languageCode = Locale.ENGLISH),
            randomTranslation("lesson", languageCode = Locale.FRENCH),
        )

        presenter.test {
            assertEquals(
                listOf(
                    FilterMenu.UiState.Item(Language(Locale.ENGLISH), 2),
                    FilterMenu.UiState.Item(Language(Locale.FRENCH), 1)
                ),
                expectMostRecentItem().languageFilter.items
            )
        }
    }

    @Test
    fun `State - languageFilter - items - exclude hidden lessons from count`() = testScope.runTest {
        every { translationsRepository.getTranslationsFlowForTools(any()) } answers {
            val tools = firstArg<Collection<String>>()
            translationsFlow.map { it.filter { it.toolCode in tools } }
        }
        lessonsFlow.value = listOf(
            randomTool("lesson", isHidden = false),
            randomTool("hidden", isHidden = true),
            randomTool("hidden2", isHidden = true),
        )
        languagesFlow.value = listOf(
            Language(Locale.ENGLISH),
            Language(Locale.FRENCH)
        )
        translationsFlow.value = listOf(
            randomTranslation("lesson", languageCode = Locale.ENGLISH),
            randomTranslation("hidden", languageCode = Locale.ENGLISH),
            randomTranslation("hidden2", languageCode = Locale.FRENCH),
        )

        presenter.test {
            assertEquals(
                listOf(FilterMenu.UiState.Item(Language(Locale.ENGLISH), 1)),
                expectMostRecentItem().languageFilter.items
            )
        }
    }
    // endregion State.languageFilter.items

    // region State.languageFilter.query
    @Test
    fun `State - languageFilter - query - persisted through state save & restore`() = testScope.runTest {
        testPresenterWithStateRestoration().test {
            expectMostRecentItem().languageFilter.query.value = "test"

            stateRestorationTester.emulateSavedInstanceStateRestore()
            assertEquals("test", expectMostRecentItem().languageFilter.query.value)
        }
    }
    // endregion State.languageFilter.query

    // region State.languageFilter Event.SelectItem
    @Test
    fun `State - languageFilter - Event - SelectItem`() = testScope.runTest {
        presenter.test {
            expectMostRecentItem().languageFilter
                .also { assertEquals(appLangFlow.value, it.selectedItem?.code) }
                .eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))

            assertEquals(Locale.FRENCH, expectMostRecentItem().languageFilter.selectedItem?.code)
        }
    }

    @Test
    fun `State - languageFilter - Event - SelectItem - independent selection per mode`() = testScope.runTest {
        presenter.test {
            assertNotNull(expectMostRecentItem()) {
                assertEquals(UiState.Mode.PERSONALIZATION, it.mode)
                it.languageFilter.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
            }
            assertNotNull(expectMostRecentItem()) {
                assertEquals(Locale.FRENCH, it.languageFilter.selectedItem?.code)
                it.eventSink(UiEvent.ChangeMode(UiState.Mode.ALL_LESSONS))
            }

            // All Lessons is unaffected by the personalized selection and still defaults to the app language
            assertNotNull(expectMostRecentItem()) {
                assertEquals(Locale.ENGLISH, it.languageFilter.selectedItem?.code)
                it.languageFilter.eventSink(FilterMenu.Event.SelectItem(Language(Locale("es"))))
            }
            assertNotNull(expectMostRecentItem()) {
                assertEquals(Locale("es"), it.languageFilter.selectedItem?.code)
                it.eventSink(UiEvent.ChangeMode(UiState.Mode.PERSONALIZATION))
            }

            // the personalized selection was preserved while on All Lessons
            assertEquals(Locale.FRENCH, expectMostRecentItem().languageFilter.selectedItem?.code)

            coVerify {
                settings.updateDashboardPersonalizedLessonsFilterLocale(Locale.FRENCH)
                settings.updateDashboardLessonsFilterLocale(Locale("es"))
            }
        }
    }
    // endregion State.languageFilter Event.SelectItem

    // region State.lessons
    @Test
    fun `State - lessons`() = testScope.runTest {
        enLessonsFlow.value = listOf(randomTool("lesson1"), randomTool("lesson2"))

        presenter.test {
            assertEquals(listOf("lesson1", "lesson2"), expectMostRecentItem().lessons.map { it.toolCode })
        }
    }

    @Test
    fun `State - lessons - Filtered by selected language`() = testScope.runTest {
        every { lessonsFlowProducer.getFlow(any(), Locale.FRENCH) } returns flowOf(listOf(randomTool("lesson")))

        presenter.test {
            with(expectMostRecentItem()) {
                assertEquals(emptyList(), lessons)
                verify(exactly = 0) { lessonsFlowProducer.getFlow(any(), Locale.FRENCH) }

                languageFilter.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
            }

            assertEquals(listOf("lesson"), expectMostRecentItem().lessons.map { it.toolCode })
            verify { lessonsFlowProducer.getFlow(any(), Locale.FRENCH) }
        }
    }

    @Test
    fun `State - lessons - passes mode to lessonsFlowProducer`() = testScope.runTest {
        presenter.test {
            val state = expectMostRecentItem()
            assertEquals(UiState.Mode.PERSONALIZATION, state.mode)
            verify { lessonsFlowProducer.getFlow(UiState.Mode.PERSONALIZATION, any()) }

            state.eventSink(UiEvent.ChangeMode(UiState.Mode.ALL_LESSONS))
            awaitItem()
            verify { lessonsFlowProducer.getFlow(UiState.Mode.ALL_LESSONS, any()) }
        }
    }

    @Test
    fun `State - lessons - Event - Click`() = testScope.runTest {
        enLessonsFlow.value = listOf(
            randomTool("lesson1"),
            randomTool("lesson2", type = Tool.Type.LESSON),
        )

        presenter.test {
            expectMostRecentItem().lessons[1].eventSink(ToolCardEvent.Click)

            val expectedIntent = context.createToolIntent(
                enLessonsFlow.value[1],
                languages = listOf(Locale.ENGLISH),
                resumeProgress = true
            )
            assertTrue(assertIs<IntentScreen>(navigator.awaitNextScreen()).intent equalsIntent expectedIntent)
        }
        verify { eventBus.post(OpenAnalyticsActionEvent(ACTION_OPEN_LESSON, "lesson2", SOURCE_LESSONS)) }
    }
    // endregion State.lessons

    // region State.featuredLessons
    @Test
    fun `State - featuredLessons`() = testScope.runTest {
        featuredLessonsFlow.value = listOf(randomTool("featured1"), randomTool("featured2"))

        presenter.test {
            assertEquals(listOf("featured1", "featured2"), expectMostRecentItem().featuredLessons.map { it.toolCode })
        }
    }

    @Test
    fun `State - featuredLessons - uses the personalized language filter`() = testScope.runTest {
        selectedPersonalizedLessonsLocale.value = Locale.FRENCH
        every { lessonsFlowProducer.getFeaturedFlow(Locale.FRENCH) } returns flowOf(listOf(randomTool("featured-fr")))

        presenter.test {
            assertEquals(listOf("featured-fr"), expectMostRecentItem().featuredLessons.map { it.toolCode })
            verify(exactly = 0) { lessonsFlowProducer.getFeaturedFlow(Locale.ENGLISH) }
        }
    }

    @Test
    fun `State - featuredLessons - cards show the app language when no personalized filter language is stored`() =
        testScope.runTest {
            featuredLessonsFlow.value = listOf(randomTool("featured"))

            presenter.test {
                assertEquals(
                    listOf(Locale.ENGLISH),
                    expectMostRecentItem().featuredLessons.map { it.secondLanguage?.code },
                )
            }
        }

    @Test
    fun `State - featuredLessons - cards show the personalized filter language`() = testScope.runTest {
        selectedPersonalizedLessonsLocale.value = Locale.FRENCH
        every { lessonsFlowProducer.getFeaturedFlow(Locale.FRENCH) } returns flowOf(listOf(randomTool("featured-fr")))

        presenter.test {
            assertEquals(listOf(Locale.FRENCH), expectMostRecentItem().featuredLessons.map { it.secondLanguage?.code })
        }
    }

    @Test
    fun `State - lessons - cards have no second language`() = testScope.runTest {
        enLessonsFlow.value = listOf(randomTool("lesson"))

        presenter.test {
            assertEquals(listOf(null), expectMostRecentItem().lessons.map { it.secondLanguage })
        }
    }

    @Test
    fun `State - featuredLessons - empty when not in personalization mode`() = testScope.runTest {
        isPersonalizationEnabled = false
        featuredLessonsFlow.value = listOf(randomTool("featured"))

        presenter.test {
            val state = expectMostRecentItem()
            assertEquals(UiState.Mode.ALL_LESSONS, state.mode)
            assertEquals(emptyList(), state.featuredLessons)
        }
    }

    @Test
    fun `State - featuredLessons - Event - Click`() = testScope.runTest {
        featuredLessonsFlow.value = listOf(randomTool("featured", type = Tool.Type.LESSON))

        presenter.test {
            expectMostRecentItem().featuredLessons[0].eventSink(ToolCardEvent.Click)

            val expectedIntent = context.createToolIntent(
                featuredLessonsFlow.value[0],
                languages = listOf(Locale.ENGLISH),
                resumeProgress = true
            )
            assertTrue(assertIs<IntentScreen>(navigator.awaitNextScreen()).intent equalsIntent expectedIntent)
        }
        verify { eventBus.post(OpenAnalyticsActionEvent(ACTION_OPEN_LESSON, "featured", SOURCE_FEATURED)) }
    }
    // endregion State.featuredLessons

    // region SideEffect - RegisterSyncTask
    @Test
    fun `SideEffect - RegisterSyncTask - Triggers initial sync`() = testScope.runTest {
        presenter.test {
            awaitItemMatching { it.dataLoaded }
            toolOrderSync.send(true)
            coVerifyAll {
                syncService.syncToolOrder(Locale.ENGLISH, "US", false)
                syncService.syncFeaturedTools(Locale.ENGLISH, "US", false)
            }
        }
    }

    @Test
    fun `SideEffect - RegisterSyncTask - uses locale from language filter`() = testScope.runTest {
        appLangFlow.value = Locale.FRENCH
        presenter.test {
            awaitItemMatching { it.dataLoaded }
            toolOrderSync.send(true)
            coVerifyAll {
                syncService.syncToolOrder(Locale.FRENCH, "US", false)
                syncService.syncFeaturedTools(Locale.FRENCH, "US", false)
            }
        }
    }

    @Test
    fun `SideEffect - RegisterSyncTask - featured lessons use the personalized language filter`() = testScope.runTest {
        presenter.test {
            val initialState = awaitItem()
            toolOrderSync.send(true)

            initialState.languageFilter.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
            awaitItemMatching { it.languageFilter.selectedItem?.code == Locale.FRENCH }
            toolOrderSync.send(true)

            coVerify { syncService.syncFeaturedTools(Locale.FRENCH, "US", false) }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `SideEffect - RegisterSyncTask - featured lessons ignore the all-lessons language filter`() =
        testScope.runTest {
            isPersonalizationEnabled = false
            presenter.test {
                val initialState = awaitItem()
                toolOrderSync.send(true)

                initialState.languageFilter.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
                awaitItemMatching { it.languageFilter.selectedItem?.code == Locale.FRENCH }
                toolOrderSync.send(true)

                coVerify { syncService.syncFeaturedTools(Locale.ENGLISH, "US", false) }
                coVerify(exactly = 0) { syncService.syncFeaturedTools(Locale.FRENCH, any(), any()) }
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `SideEffect - RegisterSyncTask - no featured sync without a country`() = testScope.runTest {
        countryFlow.value = null
        presenter.test {
            awaitItemMatching { it.dataLoaded }
            toolOrderSync.send(true)
            coVerify(exactly = 0) { syncService.syncFeaturedTools(any(), any(), any()) }
        }
    }

    @Test
    fun `SideEffect - RegisterSyncTask - re-syncs when locale changes`() = testScope.runTest {
        presenter.test {
            val initialState = awaitItem()
            toolOrderSync.send(true)
            coVerify { syncService.syncToolOrder(Locale.ENGLISH, "US", false) }

            initialState.languageFilter.eventSink(FilterMenu.Event.SelectItem(Language(Locale.FRENCH)))
            awaitItemMatching { it.languageFilter.selectedItem?.code == Locale.FRENCH }
            toolOrderSync.send(true)
            coVerify { syncService.syncToolOrder(Locale.FRENCH, "US", false) }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `SideEffect - RegisterSyncTask - re-syncs when country changes`() = testScope.runTest {
        countryFlow.value = null
        presenter.test {
            awaitItemMatching { it.dataLoaded }
            toolOrderSync.send(true)
            coVerifyAll { syncService.syncToolOrder(Locale.ENGLISH, null, false) }

            countryFlow.value = "US"
            toolOrderSync.send(true)
            coVerify {
                syncService.syncToolOrder(Locale.ENGLISH, "US", false)
                syncService.syncFeaturedTools(Locale.ENGLISH, "US", false)
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `SideEffect - RegisterSyncTask - passes force on triggered sync`() = testScope.runTest {
        presenter.test {
            awaitItemMatching { it.dataLoaded }
            toolOrderSync.send(true)
            coVerify { syncService.syncToolOrder(Locale.ENGLISH, "US", false) }

            syncTaskRegistry.triggerSyncTasks(force = true)
            toolOrderSync.send(true)
            coVerify { syncService.syncToolOrder(Locale.ENGLISH, "US", true) }
        }
    }
    // endregion SideEffect - RegisterSyncTask
}
