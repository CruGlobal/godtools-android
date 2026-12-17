package org.cru.godtools.tract.liveshare

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.SavedStateHandle
import io.mockk.every
import io.mockk.mockk
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.ccci.gto.android.common.scarlet.actioncable.model.ConfirmSubscription
import org.ccci.gto.android.common.scarlet.actioncable.model.Identifier
import org.ccci.gto.android.common.scarlet.actioncable.model.Message
import org.ccci.gto.android.common.scarlet.actioncable.model.Subscribe
import org.cru.godtools.api.TractShareService
import org.cru.godtools.api.model.NavigationEvent
import org.junit.Rule

@OptIn(ExperimentalCoroutinesApi::class)
class TractPublisherControllerTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val confirmations = Channel<ConfirmSubscription>(Channel.UNLIMITED)
    private lateinit var identifier: Identifier
    private val sentEvents = mutableListOf<NavigationEvent?>()

    private val service: TractShareService = mockk(relaxUnitFun = true) {
        every { webSocketEvents() } returns Channel()
        every { subscriptionConfirmation() } returns confirmations
        every { publisherInfo() } returns Channel()
        every { subscribe(any()) } answers { identifier = firstArg<Subscribe>().identifier }
        every { sendEvent(any()) } answers { sentEvents += firstArg<Message<NavigationEvent>>().data }
    }

    private lateinit var controller: TractPublisherController

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        controller = TractPublisherController(service, mockk(relaxed = true), SavedStateHandle())
    }

    @AfterTest
    fun cleanup() {
        controller.started = false
        Dispatchers.resetMain()
    }

    // region sendNavigationEvent()
    @Test
    fun `sendNavigationEvent() - sends each distinct event`() {
        controller.started = true

        controller.sendNavigationEvent(event(Locale.ENGLISH, page = 1))
        controller.sendNavigationEvent(event(Locale.FRENCH, page = 1))
        controller.sendNavigationEvent(event(Locale.FRENCH, page = 2))
        controller.sendNavigationEvent(event(Locale.ENGLISH, page = 1))

        assertEquals(
            listOf(
                event(Locale.ENGLISH, page = 1),
                event(Locale.FRENCH, page = 1),
                event(Locale.FRENCH, page = 2),
                event(Locale.ENGLISH, page = 1),
            ),
            sentEvents.toList()
        )
    }

    @Test
    fun `sendNavigationEvent() - ignores consecutive duplicate events`() {
        controller.started = true

        controller.sendNavigationEvent(event(Locale.FRENCH, page = 1))
        controller.sendNavigationEvent(event(Locale.FRENCH, page = 1))

        assertEquals(listOf(event(Locale.FRENCH, page = 1)), sentEvents.toList())
    }

    @Test
    fun `sendNavigationEvent() - sends an event from before publishing started once subscribed`() {
        controller.sendNavigationEvent(event(Locale.ENGLISH, page = 1))
        controller.started = true
        assertEquals(emptyList(), sentEvents.toList())

        confirmations.trySend(ConfirmSubscription(identifier))
        assertEquals(listOf(event(Locale.ENGLISH, page = 1)), sentEvents.toList())
    }

    @Test
    fun `sendNavigationEvent() - resends the last event when resubscribed`() {
        controller.started = true
        controller.sendNavigationEvent(event(Locale.ENGLISH, page = 1))

        confirmations.trySend(ConfirmSubscription(identifier))
        assertEquals(List(2) { event(Locale.ENGLISH, page = 1) }, sentEvents.toList())
    }
    // endregion sendNavigationEvent()

    private fun event(locale: Locale, page: Int) = NavigationEvent("kgp", locale, page)
}
