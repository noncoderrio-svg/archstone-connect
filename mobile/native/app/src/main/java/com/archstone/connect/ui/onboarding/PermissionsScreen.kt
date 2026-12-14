package com.archstone.connect.ui.onboarding

import android.content.ActivityNotFoundException
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.perm.PermContext
import com.archstone.connect.perm.PermKey
import com.archstone.connect.perm.PermRequest
import com.archstone.connect.perm.PermissionItem
import com.archstone.connect.perm.PermissionRegistry
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SecondaryButton
import com.archstone.connect.ui.shell.FlowPrefs
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.tour.TourScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private enum class Phase { Intro, Asking, Summary, Tour }

/** Kept for older callers: the icon of a core line. */
fun iconFor(key: PermKey): ImageVector = when (key) {
    PermKey.Notifications -> Icons.Outlined.Notifications
    PermKey.Calls -> Icons.Outlined.Call
    PermKey.Microphone -> Icons.Outlined.Mic
    PermKey.Location -> Icons.Outlined.LocationOn
    PermKey.Battery -> Icons.Outlined.BatteryChargingFull
}

/**
 * "Allow Archstone to work fully" (owner's decision for 2.0). Shown right after sign-in and once after the update, and
 * any time from More → App permissions ([onboarding] = false). The lines come from [PermissionRegistry] filtered for
 * [permContext] (role, features, Android version), so features add their own lines without touching this screen.
 * The list is explained before any system prompt; "Allow all" then runs Android's own prompts and system screens one
 * after another (an app can't grant itself anything). Refusing never blocks the app: the summary says what's off, and
 * each line opens Settings. During onboarding the first-run tour follows "Continue" once.
 */
@Composable
fun PermissionsScreen(
    onboarding: Boolean,
    onDone: () -> Unit,
    callSync: CallSyncRow? = null,
    permContext: PermContext = PermContext(Build.VERSION.SDK_INT),
    showTour: Boolean = onboarding,
    /** Shown under the list once the prompts are done (e.g. the employee-only call recordings step). */
    extra: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val items = remember(permContext) { PermissionRegistry.items(permContext) }
    var tick by remember { mutableIntStateOf(0) }
    val granted = remember(tick, items) { items.associate { it.id to runCatching { it.isGranted(context) }.getOrDefault(false) } }
    var phase by remember { mutableStateOf(if (onboarding) Phase.Intro else Phase.Summary) }
    var queue by remember { mutableStateOf<List<PermissionItem>>(emptyList()) }
    var askNext: () -> Unit = {}
    val prefs = remember { FlowPrefs.get(context) }
    val tourSeen by prefs.tourSeen.collectAsStateWithLifecycle(initialValue = true)
    val scope = rememberCoroutineScope()

    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { askNext() }
    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { askNext() }

    askNext = fun() {
        val next = queue.firstOrNull()
        if (next == null) {
            tick++
            phase = Phase.Summary
            return
        }
        queue = queue.drop(1)
        if (runCatching { next.isGranted(context) }.getOrDefault(false)) return askNext()
        when (val r = next.request(context)) {
            is PermRequest.Runtime -> if (r.permissions.isEmpty()) askNext() else runtime.launch(r.permissions.toTypedArray())
            is PermRequest.Screen -> try { screen.launch(r.intent(context)) } catch (_: ActivityNotFoundException) { askNext() } catch (_: SecurityException) { askNext() }
            PermRequest.None -> askNext()
        }
    }

    fun allowAll() {
        queue = items.filterNot { granted[it.id] == true }
        phase = Phase.Asking
        askNext()
    }

    fun openSettings(item: PermissionItem) {
        runCatching { context.startActivity(item.settings(context)) }
    }

    // Back from Settings: show what changed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    if (phase == Phase.Tour) {
        TourScreen(onDone = onDone)
        return
    }

    val allOn = items.all { granted[it.id] == true || it.optional }

    Column(Modifier.fillMaxSize().background(Crm.colors.bg)) {
        if (!onboarding) {
            CrmTopBar("App permissions", onBack = onDone)
        } else {
            Spacer(Modifier.statusBarsPadding())
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onboarding) {
                Spacer(Modifier.height(24.dp))
                IconChip(Icons.Outlined.PhoneInTalk, t = Tone.Brand, size = ChipSize.Lg, solid = true)
                Text("Allow Archstone to work fully", style = CrmText.pageTitle.copy(fontSize = 26.sp, lineHeight = 32.sp), color = Crm.colors.ink)
                AnimatedContent(phase, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "lead") { p ->
                    Text(
                        if (p == Phase.Summary) {
                            if (allOn) "All set. Everything is allowed." else "You can switch these on any time in More → App permissions."
                        } else "Android will ask you about each of these next. Here is why the app needs them.",
                        style = CrmText.body, color = Crm.colors.muted,
                    )
                }
                Spacer(Modifier.height(4.dp))
            } else {
                Text(
                    "What Archstone may use on this phone. Tap one that isn't allowed to open Settings.",
                    style = CrmText.body, color = Crm.colors.muted, modifier = Modifier.padding(top = 12.dp),
                )
            }
            items.forEach { item ->
                PermissionRow(
                    item = item,
                    status = if (phase == Phase.Summary) granted[item.id] else null,
                    onClick = if (phase == Phase.Summary && granted[item.id] == false) ({ openSettings(item) }) else null,
                )
            }
            if (callSync != null && phase == Phase.Summary) CallSyncCard(callSync)
            if (extra != null && phase == Phase.Summary) extra()
            Spacer(Modifier.height(8.dp))
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (phase) {
                Phase.Intro -> {
                    BigButton("Allow all", ::allowAll)
                    GhostButton("Not now", { phase = Phase.Summary; tick++ }, Modifier.fillMaxWidth(), color = Crm.colors.body)
                }
                Phase.Asking -> BigButton("Allow all", {}, loading = true)
                Phase.Summary -> {
                    if (!allOn) {
                        CrmButton("Ask again for the ones not allowed", ::allowAll, Modifier.fillMaxWidth(), ButtonVariant.Secondary, ButtonSize.Lg)
                    }
                    if (onboarding) BigButton("Continue", {
                        if (showTour && !tourSeen) phase = Phase.Tour else scope.launch { onDone() }
                    })
                }
                Phase.Tour -> Unit
            }
        }
    }
}

@Composable
private fun PermissionRow(item: PermissionItem, status: Boolean?, onClick: (() -> Unit)?) {
    val c = Crm.colors
    val refused = status == false && !item.optional
    CrmCard(onClick = onClick, tone = if (refused) Tone.Warn else null) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconChip(item.icon, t = if (status == true) Tone.Ok else Tone.Brand, size = ChipSize.Lg)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = CrmText.rowTitle, color = c.ink)
                Text(item.why, style = CrmText.hint, color = c.muted)
                when {
                    status == true -> Pill("Allowed", Tone.Ok, Modifier.padding(top = 6.dp), icon = Icons.Outlined.CheckCircle)
                    status == false && item.optional -> Pill("Optional — tap to switch on", Tone.Slate, Modifier.padding(top = 6.dp), icon = Icons.Outlined.Settings)
                    status == false -> Pill("Not allowed — tap to open Settings", Tone.Warn, Modifier.padding(top = 6.dp), icon = Icons.Outlined.Settings)
                    else -> {}
                }
            }
        }
    }
}

/** Call sync also needs to be paired once with the CRM (its own screens, unchanged from app 1.5). */
data class CallSyncRow(val signedIn: Boolean, val busy: Boolean, val onOpen: () -> Unit)

@Composable
private fun CallSyncCard(row: CallSyncRow) {
    val c = Crm.colors
    CrmCard(tone = Tone.Accent) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (row.signedIn) "Call sync is on" else "Turn on call sync", style = CrmText.cardTitle, color = c.ink)
            Text(
                if (row.signedIn) "Your calls are saved to the right lead after each call."
                else "Connect this phone once so your calls are saved to the right lead. Recordings from your phone's own recorder are uploaded too; the app itself never records.",
                style = CrmText.hint, color = c.body,
            )
            SecondaryButton(onClick = row.onOpen, enabled = !row.busy, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (row.signedIn) "Open call sync" else "Connect call sync")
            }
        }
    }
}
