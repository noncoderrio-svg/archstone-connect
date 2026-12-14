package com.archstone.connect.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.CardHeader
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET

/** Lists several manage screens need for their filters. */
interface CommonApi {
    @GET("projects") suspend fun projects(): ProjectsList
    @GET("directory") suspend fun directory(): PeopleDirectory
    @GET("brief") suspend fun brief(): BriefProgress
}

@Serializable
data class ProjectRef(val id: Long = 0, val name: String = "")

@Serializable
data class ProjectsList(val projects: List<ProjectRef> = emptyList())

@Serializable
data class PersonRef(val id: Long = 0, val name: String = "", val role: String = "")

/** GET /api/directory, with the team ids the native Directory model leaves out. */
@Serializable
data class PeopleDirectory(
    val users: List<PersonRef> = emptyList(),
    @SerialName("team_ids") val teamIds: List<Long>? = null,
    val canReassign: Boolean = false,
)

/** One monthly goal (server/services/targets.ts roleTargets). `unit` = "lakhs" for money. */
@Serializable
data class Goal(
    val key: String = "",
    val label: String = "",
    val unit: String = "",
    val target: Double = 0.0,
    val actual: Double = 0.0,
    val progress: Int? = null,
)

/** GET /api/brief `progress` (targetProgress): this month's goals for the signed-in person. */
@Serializable
data class TargetProgress(
    val month: String = "",
    val streak: Int = 0,
    @SerialName("connect_rate") val connectRate: Int = 0,
    @SerialName("talk_minutes") val talkMinutes: Int = 0,
    val goals: List<Goal> = emptyList(),
    val score: Int? = null,
)

@Serializable
data class BriefProgress(val progress: TargetProgress? = null)

object Goals {
    fun text(g: Goal, v: Double): String = if (g.unit == "lakhs") "₹${Fmt.trimNum(v)} L" else Fmt.trimNum(v)

    /** Target met colour: 100%+ ok, 60%+ brand, else danger; no target = neutral (web Team targets). */
    fun tone(score: Int?): Tone = when {
        score == null -> Tone.Slate
        score >= 100 -> Tone.Ok
        score >= 60 -> Tone.Brand
        else -> Tone.Danger
    }

    fun badge(score: Int?) = if (score == null) "No target" else "$score% met"
}

/** This month's goals with progress bars (web Team → Targets row, Home target card). */
@Composable
fun GoalsCard(title: String, goals: List<Goal>, score: Int?, modifier: Modifier = Modifier, hint: String? = null) {
    CrmCard(modifier, padding = PaddingValues(0.dp), tone = Tone.Gold) {
        Column {
            CardHeader(title, icon = CrmIcons.Crosshair, iconTone = Tone.Gold, hint = hint)
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Target met", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                    Pill(Goals.badge(score), Goals.tone(score))
                }
                if (goals.isEmpty()) Text("No goals for this role.", style = CrmText.hint, color = Crm.colors.muted)
                goals.forEach { g ->
                    Column(Modifier.fillMaxWidth()) {
                        Row {
                            Text(g.label, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                            Text("${Goals.text(g, g.actual)} / ${if (g.target > 0) Goals.text(g, g.target) else "—"}", style = CrmText.label, color = Crm.colors.body)
                        }
                        if (g.progress != null) ProgressBar(g.progress / 100f, Modifier.padding(top = 4.dp), t = Goals.tone(g.progress), height = 6.dp)
                    }
                }
            }
        }
    }
}

/** Lead sources (shared/domain.ts SOURCES). */
val CRM_SOURCES = listOf(
    "Website", "Meta Ads", "Google Ads", "WhatsApp", "99acres", "MagicBricks", "Housing.com", "Walk-in", "Referral", "Channel Partner", "Sheet Upload", "Manual",
)
