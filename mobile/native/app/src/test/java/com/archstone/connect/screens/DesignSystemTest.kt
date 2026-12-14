package com.archstone.connect.screens

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BarChart
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CardHeader
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ColumnChart
import com.archstone.connect.ui.design.CrmBottomBar
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.CrmUnderlineTabs
import com.archstone.connect.ui.design.Delta
import com.archstone.connect.ui.design.DonutChart
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.HeroBanner
import com.archstone.connect.ui.design.HeroStat
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LineChart
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.NavItem
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.Ring
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.heroInk
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The design system on one page per area (ui/design), light and dark, so the owner can compare it with the web
 * references in mobile/native/design-ref/. Written to app/screenshots/design_*.png by recordRoborazziDebug.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h1400dp-xhdpi", application = ScreenshotApp::class)
class DesignSystemTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    private val mode get() = if (dark) "dark" else "light"

    private fun page(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) {
                ArchstoneTheme(dark = dark) { PageBackground { content() } }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/design_${name}_$mode.png")
    }

    @Test fun foundations() = page("foundations") {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            CrmTopBar("Design system", subtitle = "Archstone Connect · ui/design", onBack = {})
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                HeroBanner {
                    Column {
                        Text("Monday, 14 December", style = CrmText.label, color = heroInk.copy(alpha = 0.8f))
                        Text("Good morning,", style = CrmText.cardTitle, color = heroInk)
                        Text("Asha", style = CrmText.hero, color = heroInk)
                    }
                }
                PageBand("Leads", subtitle = "16 enquiries", icon = CrmIcons.Users) {
                    ChipRow(contentPadding = PaddingValues(0.dp)) {
                        CrmButton("Duplicates (2)", {}, icon = CrmIcons.CopyPlus, size = ButtonSize.Sm)
                        CrmButton("Add lead", {}, variant = ButtonVariant.Primary, icon = CrmIcons.Plus, size = ButtonSize.Sm)
                    }
                }
                Text("Display heading", style = CrmText.display, color = com.archstone.connect.ui.theme.Crm.colors.ink)
                Text("Page title", style = CrmText.pageTitle, color = com.archstone.connect.ui.theme.Crm.colors.ink)
                Text("Body text reads at 15sp with a comfortable line height.", style = CrmText.body, color = com.archstone.connect.ui.theme.Crm.colors.body)
                SectionHeader("Buttons")
                BigButton("Primary action", {}, icon = CrmIcons.PhoneCall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton("Secondary", {}, Modifier.weight(1f))
                    CrmButton("Soft", {}, Modifier.weight(1f), variant = ButtonVariant.Soft)
                    CrmButton("Ghost", {}, Modifier.weight(1f), variant = ButtonVariant.Ghost)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton("Delete", {}, Modifier.weight(1f), variant = ButtonVariant.Danger, icon = CrmIcons.Trash2)
                    CrmButton("WhatsApp", {}, Modifier.weight(1f), variant = ButtonVariant.WhatsApp, icon = CrmIcons.MessageCircle)
                }
                SectionHeader("Chips, badges, tags")
                ChipRow(contentPadding = PaddingValues(0.dp)) {
                    CrmChip("Hot", true, {}, icon = CrmIcons.Flame)
                    CrmChip("Overdue follow-up", false, {}, icon = CrmIcons.AlarmClock, count = 3)
                    CrmChip("New today", false, {})
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StageChip("Not Contacted"); StageChip("Site Visit"); TemperatureChip("Hot"); Pill("Possible duplicate", Tone.Violet, icon = CrmIcons.CopyPlus)
                }
                CrmTabs(listOf(TabItem("All", 16), TabItem("Not Contacted", 10), TabItem("Contacted", 2), TabItem("Qualified", 1)), 0, {})
                CrmUnderlineTabs(listOf(TabItem("Activity"), TabItem("Follow-ups", 2), TabItem("Details")), 1, {})
                Segmented(listOf(SegmentOption(0, "Overdue", 2), SegmentOption(1, "Today", 3), SegmentOption(2, "Upcoming"), SegmentOption(3, "Done")), 0, {})
            }
        }
    }

    @Test fun components() = page("components") {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SearchField("", {}, "Name, phone, email or lead ID")
            CrmTextField("asha.patil@archstone.in", {}, label = "Email or mobile number", leadingIcon = CrmIcons.UserRound)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("New today", "12", Modifier.weight(1f), Tone.Brand, CrmIcons.UserPlus, delta = Delta(20.0, "vs last week"))
                StatTile("Overdue", "4", Modifier.weight(1f), Tone.Danger, CrmIcons.AlarmClock, alert = true, hint = "Clear these first")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Calls today", "38", Modifier.weight(1f), Tone.Accent, spark = listOf(3f, 5f, 4f, 8f, 6f, 9f, 11f))
                StatTile("Loading", "", Modifier.weight(1f), Tone.Violet, loading = true)
            }
            HeroStat("Bookings this month", "₹ 4.2 Cr", hint = "7 units · 3 projects", icon = CrmIcons.Building2)
            CrmCard(padding = PaddingValues(0.dp)) {
                Column {
                    CardHeader("Needs you now", icon = CrmIcons.Zap, hint = "Tap a number to open its list", count = 3, action = "See all", onAction = {})
                    ListRow("Priya Nair", subtitle = "Call back · Overdue 25 min", leading = { Avatar("Priya Nair", Tone.Danger) }, chevron = true, onClick = {})
                    Hairline(inset = 72.dp)
                    ListRow("Site visit — Harbour Square", subtitle = "Today 4:30 pm · Powai", icon = CrmIcons.MapPin, iconTone = Tone.Ok, chevron = true, onClick = {})
                    Hairline(inset = 72.dp)
                    SwitchRow("Hey CRM", true, {}, line = "Listening while the app is open")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconChip(CrmIcons.PhoneCall); IconChip(CrmIcons.Flame, t = Tone.Danger); IconChip(CrmIcons.Sparkles, t = Tone.Violet, solid = true)
                Ring(0.68f) { Text("68%", style = CrmText.label) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProgressBar(0.72f); ProgressBar(0.4f, t = Tone.Ok); Skeleton(Modifier.fillMaxWidth(), 14.dp)
                }
            }
            ErrorNote("No internet. Your note is kept and sent when you're back online.", onRetry = {})
            Notice("This lead is booked. Only an admin or site head can change its stage.")
            CrmCard { EmptyState(CrmIcons.CalendarCheck, "Nothing due today", "Follow-ups you set will show up here on the day.") }
        }
    }

    @Test fun charts() = page("charts") {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                CrmCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Lead funnel", style = CrmText.cardTitle)
                        BarChart(listOf(ChartPoint("New", 120f), ChartPoint("Contacted", 84f), ChartPoint("Site visit", 31f), ChartPoint("Booked", 9f)))
                    }
                }
                CrmCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Lead sources", style = CrmText.cardTitle)
                        DonutChart(listOf(ChartPoint("Meta Ads", 54f), ChartPoint("Website", 31f), ChartPoint("99acres", 18f), ChartPoint("Walk-in", 7f)), centerLabel = "Leads")
                    }
                }
                CrmCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Calls this week", style = CrmText.cardTitle)
                        ColumnChart(listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").mapIndexed { i, d -> ChartPoint(d, listOf(22f, 31f, 18f, 40f, 36f, 12f, 5f)[i]) })
                    }
                }
                CrmCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Bookings trend", style = CrmText.cardTitle)
                        LineChart((1..10).map { ChartPoint("${it} Dec", listOf(2f, 3f, 3f, 5f, 4f, 6f, 8f, 7f, 9f, 11f)[it - 1]) })
                    }
                }
            }
            Box(Modifier.height(8.dp))
            CrmBottomBar(
                listOf(NavItem("home", "Home", CrmIcons.LayoutDashboard), NavItem("leads", "Leads", CrmIcons.Users), NavItem("calls", "Calls", CrmIcons.PhoneCall),
                    NavItem("followups", "Follow-ups", CrmIcons.AlarmClock, badge = 3), NavItem("more", "More", CrmIcons.Ellipsis)),
                selected = "leads", onSelect = {},
            )
        }
    }
}
