@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.calls

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.CrmUnderlineTabs
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.TabItem

/** The calls admin tabs this person may open, in the web's order. */
fun adminCallsTabs(session: Session): List<CallsAdminRules.Tab> = CallsAdminRules.tabs(session::can)

/** One admin tab's content, for the Calls page shell (which also holds Overview, Calls and Recordings). */
@Composable
fun AdminCallsTabContent(
    tab: CallsAdminRules.Tab, graph: AppGraph, session: Session, modifier: Modifier = Modifier,
    onOpenLead: (Long) -> Unit = {}, onOpenTeam: () -> Unit = {}, onAccessChanged: () -> Unit = {},
) = when (tab) {
    CallsAdminRules.Tab.Queue -> CallsReviewQueueTab(graph, session, onOpenLead, modifier)
    CallsAdminRules.Tab.Phones -> CallsPhonesTab(graph, session, modifier)
    CallsAdminRules.Tab.Trash -> CallsTrashTab(graph, session, modifier)
    CallsAdminRules.Tab.Access -> CallsAccessTab(graph, session, onOpenTeam, onAccessChanged, modifier)
}

/**
 * A page with the four calls admin tabs (Review queue, Phones, Trash, Access), each shown only with its permission.
 * Used until the Calls page shell takes the tabs in; it can also be opened on its own.
 */
@Composable
fun AdminCallsScreen(
    graph: AppGraph, session: Session, onBack: () -> Unit,
    start: CallsAdminRules.Tab? = null, onOpenLead: (Long) -> Unit = {}, onOpenTeam: () -> Unit = {},
) {
    val tabs = remember(session) { adminCallsTabs(session) }
    var index by remember { mutableIntStateOf(tabs.indexOf(start).coerceAtLeast(0)) }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Calls and Recordings", subtitle = tabs.getOrNull(index)?.label, onBack = onBack)
            if (tabs.isEmpty()) { NoAccess(); return@Column }
            PageBand(
                "Calls admin", Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 4.dp),
                subtitle = "Review unmatched calls, look after company phones, restore deleted calls and set who may listen.",
                icon = CrmIcons.PhoneCall, iconTone = Tone.Brand,
            )
            if (tabs.size > 1) CrmUnderlineTabs(tabs.map { TabItem(it.label) }, index, { index = it })
            AdminCallsTabContent(tabs[index], graph, session, Modifier.weight(1f), onOpenLead, onOpenTeam)
        }
    }
}
