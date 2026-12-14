package com.archstone.connect.ui.tour

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.shell.FlowPrefs
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch

/** One card of the first-run tour. */
data class TourCard(@StringRes val title: Int, @StringRes val line: Int, val icon: ImageVector, val tone: Tone)

/** The three cards (contract C.4: "3-card first-run tour, skippable"). */
val TOUR_CARDS = listOf(
    TourCard(R.string.flow_tour_1_title, R.string.flow_tour_1_line, Icons.Outlined.WbSunny, Tone.Brand),
    TourCard(R.string.flow_tour_2_title, R.string.flow_tour_2_line, Icons.Outlined.AddCircleOutline, Tone.Accent),
    TourCard(R.string.flow_tour_3_title, R.string.flow_tour_3_line, Icons.Outlined.PhoneInTalk, Tone.Ok),
)

/**
 * The first-run tour: three swipeable cards, "Skip" on every card, the large-text switch on the last one.
 * [onDone] runs after Skip or "Get started"; the tour is marked seen either way so it never shows again by itself
 * (it can be replayed from Display & text size).
 */
@Composable
fun TourScreen(onDone: () -> Unit, cards: List<TourCard> = TOUR_CARDS) {
    val context = LocalContext.current
    val prefs = remember { FlowPrefs.get(context) }
    val large by prefs.largeText.collectAsStateWithLifecycle(initialValue = false)
    val pager = rememberPagerState { cards.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == cards.lastIndex
    val finish: () -> Unit = { scope.launch { prefs.markTourSeen(); onDone() } }

    PageBackground {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                if (!last) GhostButton(stringResource(R.string.flow_tour_skip), finish, color = Crm.colors.body)
                else Spacer(Modifier.height(48.dp))
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                val card = cards[page]
                Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                    CrmCard(tone = card.tone) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            IconChip(card.icon, t = card.tone, size = ChipSize.Lg, solid = true)
                            Spacer(Modifier.height(20.dp))
                            Text(
                                stringResource(card.title), style = CrmText.pageTitle.copy(fontSize = 24.sp, lineHeight = 30.sp),
                                color = Crm.colors.ink, textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(stringResource(card.line), style = CrmText.body, color = Crm.colors.body, textAlign = TextAlign.Center)
                            if (page == cards.lastIndex) {
                                Spacer(Modifier.height(20.dp))
                                SwitchRow(
                                    stringResource(R.string.flow_large_text), large, { on -> scope.launch { prefs.setLargeText(on) } },
                                    line = stringResource(R.string.flow_large_text_line),
                                )
                            }
                        }
                    }
                }
            }
            val step = stringResource(R.string.flow_tour_step, pager.currentPage + 1, cards.size)
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics { contentDescription = step }, horizontalArrangement = Arrangement.Center) {
                cards.indices.forEach { i ->
                    val on = i == pager.currentPage
                    val w by animateDpAsState(if (on) 22.dp else 8.dp, label = "dot")
                    val color by animateColorAsState(if (on) Crm.colors.brand else Crm.colors.line, label = "dotColor")
                    Box(Modifier.padding(horizontal = 4.dp).height(8.dp).width(w).clip(CircleShape).background(color))
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                BigButton(
                    stringResource(if (last) R.string.flow_tour_start else R.string.flow_tour_next),
                    { if (last) finish() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                )
            }
        }
    }
}
