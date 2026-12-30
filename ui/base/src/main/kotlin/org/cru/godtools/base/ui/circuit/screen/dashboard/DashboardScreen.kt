package org.cru.godtools.base.ui.circuit.screen.dashboard

import com.slack.circuit.runtime.screen.ParcelableScreen
import kotlinx.parcelize.Parcelize
import org.cru.godtools.base.ui.circuit.screen.dashboard.page.DashboardPage
import org.cru.godtools.base.ui.circuit.screen.dashboard.page.LessonsScreen

@Parcelize
data class DashboardScreen(val initialPage: DashboardPage = LessonsScreen) : ParcelableScreen
