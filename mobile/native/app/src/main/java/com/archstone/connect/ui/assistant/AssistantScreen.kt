package com.archstone.connect.ui.assistant

import androidx.compose.material.icons.outlined.Shield
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.brandGradient
import com.archstone.connect.ui.design.crmFieldColors
import com.archstone.connect.ui.design.SecondaryButton
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import com.archstone.connect.R
import com.archstone.connect.ui.design.Notice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Hearing
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.data.CardView
import com.archstone.connect.data.JobView
import com.archstone.connect.data.VoiceConfig
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.voice.VoiceHub
import com.archstone.connect.voice.VoiceLang
import com.archstone.connect.voice.WakeWord
import kotlinx.coroutines.delay

/** What the screen needs from outside (navigation), so previews and tests can pass fakes. */
data class AssistantNav(
    val back: (() -> Unit)?,
    /** Where Past chats come from; null = the app's own signed-in client. */
    val pastChats: PastChatsSource? = null,
)

@Composable
fun AssistantScreen(vm: AssistantViewModel, nav: AssistantNav, startListening: Boolean = false) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val config by vm.voice.config.collectAsStateWithLifecycle()
    val wakeUi by vm.voice.wakeUi.collectAsStateWithLifecycle()
    val wakeOn by vm.voice.wakeOn.collectAsStateWithLifecycle()
    val woke by vm.voice.woke.collectAsStateWithLifecycle()

    // Android's microphone prompt: only right after the person's tap on the mic or the "Hey CRM" switch.
    var micFor by remember { mutableStateOf<String?>(null) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when (micFor) {
            "ask" -> if (granted) vm.micGranted()
            "wake" -> if (granted) vm.voice.setWakeSwitch(true)
        }
        micFor = null
    }
    LaunchedEffect(ui.askMic) {
        if (ui.askMic) { vm.micPromptShown(); micFor = "ask"; micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
    }
    // The floating mic opens the screen listening, once (not again when coming back from another page).
    var autoStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (startListening && !autoStarted) { autoStarted = true; vm.startListening() } }
    LaunchedEffect(woke) { if (woke != null) vm.voice.takeWoke()?.let(vm::onWake) }
    // Leaving the screen stops listening and reading (the chat stays while the app is open).
    DisposableEffect(Unit) { onDispose { vm.stop() } }

    AssistantContent(
        ui = ui,
        config = config,
        lang = vm.voice.lang,
        wakeUi = wakeUi,
        wakeOn = wakeOn,
        wakeAllowed = vm.voice.wakeAllowed,
        voiceAllowed = vm.voice.voiceAllowed,
        role = vm.role,
        // Past chats come from the app's signed-in client unless a test passes its own.
        nav = if (nav.pastChats != null) nav else nav.copy(pastChats = remember {
            (context.applicationContext as? com.archstone.connect.ArchstoneApplication)
                ?.let { app -> runCatching { PastChatsRepository(app.graph.client) }.getOrNull() }
        }),
        actions = AssistantActions(
            ask = vm::askTyped,
            mic = {
                when (ui.phase) {
                    Phase.Listening, Phase.AwaitingAnswer -> vm.finishListening()
                    Phase.Thinking, Phase.Speaking -> vm.stop()
                    Phase.Idle, Phase.Review -> vm.startListening()
                }
            },
            holdStart = { if (ui.phase == Phase.Idle || ui.phase == Phase.Review) vm.startListening(hold = true) },
            holdEnd = vm::finishListening,
            cancelListen = vm::cancelListening,
            sendReview = vm::sendReview,
            dropReview = vm::dropReview,
            sayAgain = { vm.dropReview(); vm.startListening() },
            openSettings = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            stop = vm::stop,
            newChat = vm::newChat,
            mute = vm::setMuted,
            read = { line -> if (ui.reading == line.id) vm.stopReading() else vm.readAloud(line.text, line.id) },
            pickLang = vm::pickLang,
            wake = { on ->
                if (!on) vm.voice.setWakeSwitch(false)
                else if (vm.voice.input.micAllowed()) vm.voice.setWakeSwitch(true)
                else { micFor = "wake"; micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            },
            confirm = { card, reason, typed -> vm.tap(card, true, reason, typed) },
            cancel = { card -> vm.tap(card, false) },
            refresh = { card, show -> vm.refresh(card, show) },
            openPast = vm::openConversation,
        ),
    )
}

data class AssistantActions(
    val ask: (String) -> Unit,
    val mic: () -> Unit,
    val stop: () -> Unit,
    val newChat: () -> Unit,
    val mute: (Boolean) -> Unit,
    val read: (ChatLine) -> Unit,
    val pickLang: (VoiceLang) -> Unit,
    val wake: (Boolean) -> Unit,
    val confirm: (CardView, String, String) -> Unit,
    val cancel: (CardView) -> Unit,
    val refresh: (CardView, Boolean) -> Unit,
    /** Section E: hold-to-talk started / let go, listening swiped away, the edited words of a change. */
    val holdStart: () -> Unit = {},
    val holdEnd: () -> Unit = {},
    val cancelListen: () -> Unit = {},
    val sendReview: (String) -> Unit = {},
    val dropReview: () -> Unit = {},
    val sayAgain: () -> Unit = {},
    val openSettings: () -> Unit = {},
    /** A past chat was picked: show it and carry on in it. */
    val openPast: (ConversationView) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AssistantContent(
    ui: AssistantUi,
    config: VoiceConfig?,
    lang: VoiceLang,
    wakeUi: VoiceHub.WakeUi,
    wakeOn: Boolean,
    wakeAllowed: Boolean,
    voiceAllowed: Boolean,
    role: String,
    nav: AssistantNav,
    actions: AssistantActions,
    /** Screenshots: open with the Past chats sheet up. */
    initialPast: Boolean = false,
) {
    val c = Crm.colors
    val list = rememberLazyListState()
    var showPast by rememberSaveable { mutableStateOf(initialPast) }
    val past = nav.pastChats
    if (showPast && past != null) PastChatsSheet(past, onOpen = { view -> showPast = false; actions.openPast(view) }, onDismiss = { showPast = false })
    // Item 0 is the voice settings row, then the chat lines, then the status row.
    LaunchedEffect(ui.lines.size, ui.phase) { if (ui.lines.isNotEmpty()) list.animateScrollToItem(ui.lines.size + 1) }

    Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        CrmTopBar(
            title = config?.assistantName?.ifBlank { null } ?: "Ask AI",
            subtitle = when (ui.phase) {
                Phase.Listening -> stringResource(R.string.voice_listening)
                Phase.AwaitingAnswer -> "Waiting for yes or no…"
                Phase.Thinking -> ui.step ?: stringResource(R.string.voice_thinking)
                Phase.Speaking -> stringResource(R.string.voice_speaking)
                Phase.Review -> stringResource(R.string.voice_review_title)
                Phase.Idle -> "Ask about your work"
            },
            onBack = nav.back,
        ) {
            IconAction(
                if (ui.muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                if (ui.muted) "Read answers aloud" else "Stop reading answers aloud",
                { actions.mute(!ui.muted) },
            )
            IconAction(Icons.Outlined.AddComment, "New chat", actions.newChat)
            if (nav.pastChats != null) IconAction(Icons.Outlined.History, "Past chats", { showPast = true })
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // The voice language and "Hey CRM" switch scroll away with the chat instead of taking a fixed band.
            item(key = "voice-bar") { VoiceBar(config, lang, wakeUi, wakeOn, wakeAllowed, voiceAllowed, actions) }
            if (ui.lines.isEmpty()) item { Welcome(config, role, actions.ask) }
            items(ui.lines, key = { it.id }) { line ->
                if (line.mine) MyBubble(line.text)
                else AnswerBubble(line, ui, actions)
            }
            item {
                when (ui.phase) {
                    Phase.Thinking -> ThinkingRow(ui.step, actions.stop)
                    Phase.Listening, Phase.AwaitingAnswer -> VoiceListeningCard(ui, actions.mic, actions.cancelListen)
                    Phase.Review -> ui.review?.let { words -> ReviewCard(words, actions.sendReview, actions.sayAgain, actions.dropReview) }
                        ?: Spacer(Modifier.height(4.dp))
                    else -> Spacer(Modifier.height(4.dp))
                }
            }
        }

        // Haptic when listening starts and stops (section E.3).
        val haptics = LocalHapticFeedback.current
        val listeningNow = ui.phase == Phase.Listening || ui.phase == Phase.AwaitingAnswer
        var wasListening by remember { mutableStateOf(listeningNow) }
        LaunchedEffect(listeningNow) {
            if (listeningNow != wasListening) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            wasListening = listeningNow
        }
        AnimatedVisibility(ui.status.isNotBlank() && ui.phase != Phase.Listening) {
            if (ui.micBlocked) {
                Notice(ui.status, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), stringResource(R.string.voice_open_settings), actions.openSettings)
            } else {
                Text(ui.status, style = CrmText.hint, color = c.body,
                    modifier = Modifier.fillMaxWidth().background(c.surface2).padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        InputBar(ui.phase, voiceAllowed, actions, ui.level)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceBar(
    config: VoiceConfig?,
    lang: VoiceLang,
    wakeUi: VoiceHub.WakeUi,
    wakeOn: Boolean,
    wakeAllowed: Boolean,
    voiceAllowed: Boolean,
    actions: AssistantActions,
) {
    val c = Crm.colors
    val langs = config?.languages?.mapNotNull { VoiceLang.of(it) }.orEmpty()
    if (!voiceAllowed && !wakeAllowed) return
    Column(Modifier.fillMaxWidth()) {
        if (voiceAllowed && langs.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Voice", style = CrmText.label, color = c.muted)
                langs.forEach { l ->
                    CrmChip(l.label, l == lang, onClick = { actions.pickLang(l) })
                }
            }
        }
        if (wakeAllowed) {
            CrmCard(Modifier.padding(vertical = 6.dp), padding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconChip(Icons.Outlined.Hearing, t = if (wakeUi == VoiceHub.WakeUi.Listening) com.archstone.connect.data.Domain.Tone.Brand else com.archstone.connect.data.Domain.Tone.Slate, size = ChipSize.Sm)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Say “${WakeWord.LABEL}”", style = CrmText.rowTitle, color = c.ink)
                        Text(wakeLine(wakeUi), style = CrmText.hint, color = if (wakeUi == VoiceHub.WakeUi.Blocked) c.dangerInk else c.muted)
                    }
                    CrmSwitch(wakeOn, actions.wake, "Hey CRM wake word")
                }
            }
        }
    }
}

private fun wakeLine(w: VoiceHub.WakeUi) = when (w) {
    VoiceHub.WakeUi.Off -> "Off. Only while the app is open on screen."
    VoiceHub.WakeUi.Listening -> "Listening while the app is open. Nothing is recorded."
    VoiceHub.WakeUi.Paused -> "Paused while the assistant talks or the app is hidden."
    VoiceHub.WakeUi.Blocked -> "The microphone is off for Archstone. Allow it in Settings, then switch this on again."
    VoiceHub.WakeUi.Unsupported -> "This phone can't listen for “Hey CRM” in this language."
    VoiceHub.WakeUi.NotAllowed -> "Switched off by your admin."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Welcome(config: VoiceConfig?, role: String, ask: (String) -> Unit) {
    val c = Crm.colors
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(c.violetSoft), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.AutoAwesome, null, tint = c.violet, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(config?.welcomeMessage?.ifBlank { null } ?: "Hi! Ask me anything about your work in the CRM.",
            style = CrmText.cardTitle, color = c.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text("Type below, or tap the mic and speak. I never change anything without your Yes.",
            style = CrmText.hint, color = c.muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Suggestions.forRole(role).forEach { q ->
                Surface(
                    shape = CrmShape.chip, color = c.surface, border = BorderStroke(1.dp, c.line),
                    modifier = Modifier.clip(CrmShape.chip).clickable { ask(q) },
                ) { Text(q, style = CrmText.body, color = c.body, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
            }
        }
    }
}

@Composable
private fun MyBubble(text: String) {
    val c = Crm.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Box(Modifier.widthIn(max = 320.dp).clip(CrmShape.bubbleMine).background(brandGradient())) {
            Text(text, style = CrmText.body, color = c.onBrand, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
        }
    }
}

@Composable
private fun AnswerBubble(line: ChatLine, ui: AssistantUi, actions: AssistantActions) {
    val c = Crm.colors
    Column(Modifier.fillMaxWidth()) {
        if (line.text.isNotBlank()) {
            Surface(
                shape = CrmShape.bubbleTheirs,
                color = if (line.error) c.dangerSoft else c.surface,
                border = BorderStroke(1.dp, if (line.error) c.danger.copy(alpha = 0.3f) else c.line),
                modifier = Modifier.widthIn(max = 340.dp),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    if (line.error) Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.ErrorOutline, null, tint = c.dangerInk, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Couldn't answer", style = CrmText.button, color = c.dangerInk)
                    }
                    Text(markdown(line.text), style = CrmText.body, color = if (line.error) c.dangerInk else c.ink)
                    if (line.hint.isNotBlank()) Text(line.hint, style = CrmText.hint, color = c.body, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (!line.error) Row(verticalAlignment = Alignment.CenterVertically) {
                GhostButton(
                    if (ui.reading == line.id) "Stop" else "Read aloud", { actions.read(line) },
                    icon = if (ui.reading == line.id) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.VolumeUp,
                )
            }
        }
        line.job?.let { JobLine(it) }
        line.card?.let { ActionCard(it, ui.cardBusy[it.id], ui.cardErrors[it.id].orEmpty(), actions) }
    }
}

@Composable
private fun JobLine(job: JobView) {
    val c = Crm.colors
    Surface(shape = CrmShape.field, color = c.accentSoft, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Bolt, null, tint = c.accentInk, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column {
                Text(job.title.ifBlank { "Command" }, style = CrmText.rowTitle, color = c.accentInk)
                Text(job.finalText.ifBlank { job.error.ifBlank { job.progress.ifBlank { "Started. Follow it in Past chats." } } },
                    style = CrmText.hint, color = c.body)
            }
        }
    }
}

/** The card for one prepared change (web ActionCard). Yes is a plain button, never pressed for the person. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionCard(card: CardView, busy: String?, error: String, actions: AssistantActions) {
    val c = Crm.colors
    val state = CardRules.state(card.status)
    var reason by rememberSaveable(card.id) { mutableStateOf("") }
    var typed by rememberSaveable(card.id) { mutableStateOf("") }
    val clock = com.archstone.connect.ui.design.LocalClock.current
    var now by remember { mutableLongStateOf(clock.millis()) }
    LaunchedEffect(card.id, card.open) {
        while (card.open) { now = clock.millis(); delay(1000) }
    }
    val left = CardRules.msLeft(card, now)
    val timedOut = card.open && left != null && left <= 0
    // When the clock says it has run out, ask the server once: it decides (this phone's clock may be off).
    var asked by remember(card.id) { mutableStateOf("") }
    LaunchedEffect(timedOut) {
        if (timedOut && asked != card.expiresAt) { asked = card.expiresAt; actions.refresh(card, false) }
    }
    val border = when (state.tone) {
        com.archstone.connect.data.Domain.Tone.Ok -> c.ok.copy(alpha = 0.4f)
        com.archstone.connect.data.Domain.Tone.Danger -> c.danger.copy(alpha = 0.4f)
        com.archstone.connect.data.Domain.Tone.Warn -> c.warn.copy(alpha = 0.4f)
        else -> if (card.open) c.brand.copy(alpha = 0.4f) else c.line
    }
    Surface(shape = CrmShape.card, color = c.surface, border = BorderStroke(1.dp, border), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.VerifiedUser, null, tint = c.muted, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(card.label.ifBlank { "Change" }, style = CrmText.button, color = c.muted, modifier = Modifier.weight(1f))
                Pill(state.label, state.tone)
            }
            Spacer(Modifier.height(6.dp))
            Text(card.summary, style = CrmText.rowTitle, color = c.ink)
            if (card.question.isNotBlank()) Text("You asked: “${card.question}”", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(8.dp))
            Text(CardRules.countWords(card), style = CrmText.button, color = c.ink)
            val shown = card.records.take(10)
            if (shown.isNotEmpty()) {
                Surface(shape = CrmShape.field, border = BorderStroke(1.dp, c.line), color = c.surface, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                        shown.forEach { r ->
                            Column(Modifier.padding(vertical = 5.dp)) {
                                Text(buildAnnotatedString {
                                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.ink)) { append(r.name) }
                                    r.leadId?.let { withStyle(SpanStyle(color = c.muted)) { append(" #$it") } }
                                    if (!r.from.isNullOrBlank() || !r.to.isNullOrBlank()) withStyle(SpanStyle(color = c.body)) {
                                        append(" · ${r.from?.ifBlank { null } ?: "—"} → ${r.to?.ifBlank { null } ?: "—"}")
                                    }
                                }, style = CrmText.body)
                                if (!r.note.isNullOrBlank()) Text(r.note, style = CrmText.hint, color = c.muted)
                            }
                        }
                    }
                }
            }
            if (card.records.size > shown.size) Text("and ${card.records.size - shown.size} more", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(top = 4.dp))
            if (card.open) card.warnings.forEach { w ->
                Row(Modifier.padding(top = 6.dp)) {
                    Icon(Icons.Outlined.WarningAmber, null, tint = c.warnInk, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(w, style = CrmText.hint, color = c.warnInk)
                }
            }
            if (card.open && left != null) Text(if (timedOut) "Expires now" else CardRules.timeLeft(left), style = CrmText.hint, color = c.muted, modifier = Modifier.padding(top = 6.dp))
            if (card.status == "awaiting_approval") Text(CardRules.result(card), style = CrmText.body, color = c.body, modifier = Modifier.padding(top = 6.dp))

            if (card.pending && card.needsReason) {
                CrmTextField(
                    value = reason, onValueChange = { reason = it.take(300) }, singleLine = false, minLines = 2,
                    label = "Why move protected leads? (at least 5 characters)",
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (card.pending && card.highRisk) {
                CrmTextField(
                    value = typed, onValueChange = { typed = it.filter(Char::isDigit).take(4) },
                    label = "Large change: type ${card.count} to confirm",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (card.pending && card.needsApproval) Text("An admin must approve this before anything changes. Yes sends it to them.",
                style = CrmText.hint, color = c.body, modifier = Modifier.padding(top = 8.dp))

            if (card.open) Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (card.pending) CrmButton(
                    onClick = { actions.confirm(card, reason, typed) }, enabled = busy == null,
                    modifier = Modifier.weight(1f), variant = ButtonVariant.Primary, haptic = true,
                ) {
                    if (busy == "confirm") { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = c.onBrand); Spacer(Modifier.width(6.dp)) }
                    Text(if (card.needsApproval) "Send for approval" else "Yes, do it")
                }
                SecondaryButton(onClick = { actions.cancel(card) }, enabled = busy == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    if (busy == "cancel") { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)) }
                    Text("No, cancel")
                }
            }
            if (card.status == "running") Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(CardRules.result(card), style = CrmText.body, color = c.body)
            }
            if (!card.open && card.status != "running") Text(CardRules.result(card), style = CrmText.body,
                color = when (state.tone) { com.archstone.connect.data.Domain.Tone.Ok -> c.okInk; com.archstone.connect.data.Domain.Tone.Danger -> c.dangerInk; else -> c.body },
                modifier = Modifier.padding(top = 8.dp))
            if (error.isNotBlank() && (card.open || card.status == "running")) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(error, style = CrmText.hint, color = c.dangerInk, modifier = Modifier.weight(1f))
                GhostButton(if (busy == "check") "Checking…" else "Check again", { actions.refresh(card, true) }, enabled = busy == null)
            }
        }
    }
}

@Composable
private fun ThinkingRow(step: String?, stop: () -> Unit) {
    val c = Crm.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.violet)
        Spacer(Modifier.width(10.dp))
        Text(step ?: "Thinking…", style = CrmText.body, color = c.body, modifier = Modifier.weight(1f))
        GhostButton("Stop", stop)
    }
}

@Composable
private fun InputBar(phase: Phase, voiceAllowed: Boolean, actions: AssistantActions, level: Float = 0f) {
    val c = Crm.colors
    var text by rememberSaveable { mutableStateOf("") }
    val busy = phase == Phase.Thinking
    val send = { if (text.isNotBlank() && !busy) { actions.ask(text); text = "" } }
    Surface(color = c.surface, border = BorderStroke(1.dp, c.line)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text, onValueChange = { text = it.take(4000) },
                placeholder = { Text("Ask anything…") },
                maxLines = 4,
                shape = CrmShape.input,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                textStyle = CrmText.body,
                colors = crmFieldColors(),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            if (text.isNotBlank()) {
                FilledIconButton(onClick = send, enabled = !busy, modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = c.brand, contentColor = c.onBrand)) {
                    Icon(Icons.AutoMirrored.Outlined.Send, "Send")
                }
            } else if (voiceAllowed) {
                val active = phase != Phase.Idle && phase != Phase.Review
                MicButton(
                    active = active, level = if (phase == Phase.Listening || phase == Phase.AwaitingAnswer) level else 0f,
                    onTap = actions.mic, onHoldStart = actions.holdStart, onHoldEnd = actions.holdEnd, onCancel = actions.cancelListen,
                    size = 52.dp,
                )
            }
        }
        // The web's trust note under the input, always shown.
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Shield, null, Modifier.size(14.dp), tint = c.muted)
            Spacer(Modifier.width(6.dp))
            Text(TRUST_NOTE, style = CrmText.caption, color = c.muted)
        }
        }
    }
}

/** Same words as the web assistant. */
const val TRUST_NOTE = "AI can make mistakes. It only reads what you are allowed to see."

/** Light markdown for answers: **bold**, headings and list marks. Links and code show as plain words. */
fun markdown(text: String): AnnotatedString = buildAnnotatedString {
    val lines = text.replace("\r\n", "\n").split("\n")
    lines.forEachIndexed { i, raw ->
        var line = raw
        val heading = Regex("^\\s*#{1,6}\\s+").find(line)
        if (heading != null) line = line.substring(heading.range.last + 1)
        line = line.replace(Regex("^(\\s*)[-*+]\\s+"), "$1• ")
        line = line.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1").replace("`", "")
        val bold = heading != null
        var at = 0
        val parts = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__").findAll(line)
        for (m in parts) {
            val chunk = line.substring(at, m.range.first)
            if (bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(chunk) } else append(chunk)
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(m.groupValues[1].ifEmpty { m.groupValues[2] }) }
            at = m.range.last + 1
        }
        val tail = line.substring(at)
        if (bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(tail) } else append(tail)
        if (i < lines.lastIndex) append("\n")
    }
}


