package com.archstone.connect.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch

/** "Display & text size": the large-text option and the tour again. (Light/dark stays on More.) */
@Composable
fun DisplayScreen(onBack: () -> Unit, onTour: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { FlowPrefs.get(context) }
    val large by prefs.largeText.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        CrmTopBar(stringResource(R.string.flow_display_title), onBack = onBack)
        PageBackground(Modifier.weight(1f)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CrmCard {
                    SwitchRow(stringResource(R.string.flow_large_text), large, { on -> scope.launch { prefs.setLargeText(on) } },
                        line = stringResource(R.string.flow_large_text_line))
                }
                Text(stringResource(R.string.flow_large_text_sample), style = CrmText.body, color = Crm.colors.body, modifier = Modifier.padding(horizontal = 4.dp))
                CrmCard(padding = PaddingValues(0.dp)) {
                    ListRow(stringResource(R.string.flow_tour_again), subtitle = stringResource(R.string.flow_tour_again_line), icon = Icons.Outlined.Slideshow, chevron = true, onClick = onTour)
                }
            }
        }
    }
}
