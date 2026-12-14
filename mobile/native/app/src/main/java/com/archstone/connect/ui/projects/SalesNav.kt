package com.archstone.connect.ui.projects

import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.ui.bookings.BookingRules
import com.archstone.connect.ui.bookings.BookingScreen
import com.archstone.connect.ui.bookings.BookingViewModel
import com.archstone.connect.ui.bookings.BookingsScreen
import com.archstone.connect.ui.bookings.BookingsViewModel
import com.archstone.connect.ui.bookings.ReceiptScreen
import com.archstone.connect.ui.calendar.CalendarScreen
import com.archstone.connect.ui.calendar.CalendarViewModel
import com.archstone.connect.ui.payments.PaymentRules
import com.archstone.connect.ui.payments.PaymentsScreen
import com.archstone.connect.ui.payments.PaymentsViewModel
import com.archstone.connect.ui.visits.VisitsScreen
import com.archstone.connect.ui.visits.VisitsViewModel

/**
 * The sales screens' routes, gates and Navigation Compose entries in one place, so the app shell adds them with one
 * call ([salesScreens]) and opens CRM links to them with [SalesNav.routeFor].
 */
object SalesNav {
    const val VISITS = "visits"
    const val CALENDAR = "calendar"
    const val BOOKINGS = "bookings"
    const val PAYMENTS = "payments"
    const val PROJECTS = "projects"
    const val PROJECT = "project/{id}"
    const val BOOKING = "booking/{id}"
    const val RECEIPT = "booking/{id}/receipt/{paymentId}"

    fun project(id: Long) = "project/$id"
    fun booking(id: Long) = "booking/$id"
    fun receipt(bookingId: Long, paymentId: Long) = "booking/$bookingId/receipt/$paymentId"

    /** Same gates as the web menu (Layout.tsx NAV) and the server. */
    fun visitsAllowed(s: Session) = s.on("visits")
    fun calendarAllowed(s: Session) = s.on("calendar")
    fun projectsAllowed(s: Session) = s.on("projects")
    fun bookingsAllowed(s: Session) = BookingRules.visible(s)
    fun paymentsAllowed(s: Session) = PaymentRules.visible(s)

    /**
     * The native route for a CRM path the web uses (menu items, notification links), or null when it is not one of
     * these screens or the person may not open it: /visits, /calendar, /bookings (+ ?open=id), /bookings/:id/receipt/:p,
     * /payments, /projects, /projects/:id.
     */
    fun routeFor(path: String, s: Session): String? {
        val clean = path.substringBefore('#')
        val base = clean.substringBefore('?').trimEnd('/')
        val query = clean.substringAfter('?', "")
        val open = Regex("""(?:^|&)open=(\d{1,12})""").find(query)?.groupValues?.get(1)?.toLongOrNull()
        Regex("""^/bookings/(\d{1,12})/receipt/(\d{1,12})$""").find(base)?.let { m ->
            return if (bookingsAllowed(s)) receipt(m.groupValues[1].toLong(), m.groupValues[2].toLong()) else null
        }
        Regex("""^/projects/(\d{1,12})$""").find(base)?.let { m -> return if (projectsAllowed(s)) project(m.groupValues[1].toLong()) else null }
        return when (base) {
            "/visits" -> VISITS.takeIf { visitsAllowed(s) }
            "/calendar" -> CALENDAR.takeIf { calendarAllowed(s) }
            "/bookings" -> if (!bookingsAllowed(s)) null else if (open != null) booking(open) else BOOKINGS
            "/payments" -> PAYMENTS.takeIf { paymentsAllowed(s) }
            "/projects" -> PROJECTS.takeIf { projectsAllowed(s) }
            else -> null
        }
    }
}

/**
 * Adds the sales screens to the app's NavHost. [openLead] opens a lead's page. Each screen pops back if the person
 * may not use it (a stale link), and the server checks every rule again.
 */
fun NavGraphBuilder.salesScreens(
    nav: NavHostController,
    graph: AppGraph,
    session: Session,
    openLead: (Long) -> Unit,
    /** Routes that are bottom-bar tabs for this person (Visits, Bookings, Payments): they show no back arrow. */
    isTab: (String) -> Boolean = { false },
) {
    val back: () -> Unit = { nav.popBackStack() }
    val backFor: (String) -> (() -> Unit)? = { route -> if (isTab(route)) null else back }
    composable(SalesNav.VISITS) {
        if (!SalesNav.visitsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: VisitsViewModel = viewModel { VisitsViewModel(graph, session) }
        VisitsScreen(vm, graph, onBack = backFor(SalesNav.VISITS), onOpenLead = openLead)
    }
    composable(SalesNav.CALENDAR) {
        if (!SalesNav.calendarAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: CalendarViewModel = viewModel { CalendarViewModel(graph) }
        CalendarScreen(vm, onBack = back, onOpenLead = openLead)
    }
    composable(SalesNav.BOOKINGS) {
        if (!SalesNav.bookingsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: BookingsViewModel = viewModel { BookingsViewModel(graph, session) }
        BookingsScreen(vm, onBack = backFor(SalesNav.BOOKINGS), onOpenBooking = { nav.navigate(SalesNav.booking(it)) })
    }
    composable(SalesNav.BOOKING, arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
        val id = e.arguments?.getLong("id") ?: 0L
        if (!SalesNav.bookingsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: BookingViewModel = viewModel(key = "booking-$id") { BookingViewModel(graph, session, id) }
        BookingScreen(vm, onBack = back, onOpenLead = openLead, onReceipt = { b, p -> nav.navigate(SalesNav.receipt(b, p)) })
    }
    composable(SalesNav.RECEIPT, arguments = listOf(navArgument("id") { type = NavType.LongType }, navArgument("paymentId") { type = NavType.LongType })) { e ->
        val id = e.arguments?.getLong("id") ?: 0L
        val paymentId = e.arguments?.getLong("paymentId") ?: 0L
        if (!SalesNav.bookingsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: BookingViewModel = viewModel(key = "receipt-$id") { BookingViewModel(graph, session, id) }
        ReceiptScreen(vm, paymentId, onBack = back)
    }
    composable(SalesNav.PAYMENTS) {
        if (!SalesNav.paymentsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: PaymentsViewModel = viewModel { PaymentsViewModel(graph, session) }
        PaymentsScreen(
            vm, onBack = backFor(SalesNav.PAYMENTS),
            onOpenBooking = { id -> if (SalesNav.bookingsAllowed(session)) nav.navigate(SalesNav.booking(id)) },
            onOpenLead = openLead,
            onReceipt = { b, p -> if (SalesNav.bookingsAllowed(session)) nav.navigate(SalesNav.receipt(b, p)) },
        )
    }
    composable(SalesNav.PROJECTS) {
        if (!SalesNav.projectsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: ProjectsViewModel = viewModel { ProjectsViewModel(graph, session) }
        ProjectsScreen(vm, onBack = back, onOpenProject = { nav.navigate(SalesNav.project(it)) })
    }
    composable(SalesNav.PROJECT, arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
        val id = e.arguments?.getLong("id") ?: 0L
        if (!SalesNav.projectsAllowed(session)) { LaunchedEffect(Unit) { back() }; return@composable }
        val vm: InventoryViewModel = viewModel(key = "project-$id") { InventoryViewModel(graph, session, id) }
        InventoryScreen(vm, graph, onBack = back, onOpenLead = openLead)
    }
}

/** Permission-onboarding items these screens rely on. Location is already in the app's list (perm/AppPermissions.kt). */
object SalesPermissions {
    data class Item(val key: String, val title: String, val why: String, val permissions: List<String>, val optional: Boolean)

    val ITEMS = listOf(
        Item(
            key = "Location", title = "Location", why = "Site-visit check-in.",
            permissions = listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"),
            optional = true,
        ),
    )
}
