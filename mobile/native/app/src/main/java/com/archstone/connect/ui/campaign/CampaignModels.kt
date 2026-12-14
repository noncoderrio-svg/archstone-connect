package com.archstone.connect.ui.campaign

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Domain
import com.archstone.connect.data.FlexBool
import com.archstone.connect.data.LeadSummary
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The campaign-only fields of a leads row (server crm.ts: call_list_name, call_list_kind, utm_campaign). */
@Serializable
data class CampaignExtra(
    val id: Long = 0,
    @SerialName("call_list_name") val callListName: String? = null,
    @SerialName("call_list_kind") val callListKind: String? = null,
    @SerialName("utm_campaign") val utmCampaign: String? = null,
)

/** One page of GET /api/leads?kind=campaign: the usual lead rows, their list names, and stage / call-result counts. */
data class CampaignPage(
    val leads: List<LeadSummary> = emptyList(),
    val extras: Map<Long, CampaignExtra> = emptyMap(),
    val total: Int = 0,
    val stageCounts: Map<String, Int> = emptyMap(),
    val resultCounts: Map<String, Int> = emptyMap(),
)

/** A calling list (GET /api/dialer/lists): CP lists and old databases. */
@Serializable
data class CallListInfo(
    val id: Long = 0,
    val name: String = "",
    val kind: String? = null,
    @Serializable(with = FlexBool::class) val rolling: Boolean = false,
    @Serializable(with = FlexBool::class) val paused: Boolean = false,
    @SerialName("project_name") val projectName: String? = null,
    val waiting: Int = 0,
    val total: Int = 0,
    val untouched: Int? = null,
    val interested: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class CallListsResponse(val lists: List<CallListInfo> = emptyList())

/** The campaign view's rules from web Leads.tsx (mode = campaign), kept apart from the screen for tests. */
object CampaignRules {
    fun parse(o: JsonObject): CampaignPage {
        val rows = o["leads"] as? JsonArray ?: JsonArray(emptyList())
        val leads = CrmJson.decodeFromJsonElement(ListSerializer(LeadSummary.serializer()), rows)
        val extras = CrmJson.decodeFromJsonElement(ListSerializer(CampaignExtra.serializer()), rows)
        val counts = MapSerializer(String.serializer(), Int.serializer())
        fun map(key: String) = (o[key] as? JsonObject)?.let { runCatching { CrmJson.decodeFromJsonElement(counts, it) }.getOrNull() }.orEmpty()
        return CampaignPage(
            leads = leads,
            extras = extras.associateBy { it.id },
            total = o["total"]?.jsonPrimitive?.intOrNull ?: leads.size,
            stageCounts = map("stage_counts"),
            resultCounts = map("result_counts"),
        )
    }

    /** Web filterQuery for the campaign view: kind=campaign plus the chosen filters, then the page. */
    fun query(q: String, stage: String?, result: String?, list: Long?, page: Int): Map<String, String> = buildMap {
        put("kind", "campaign")
        q.trim().takeIf { it.isNotEmpty() }?.let { put("q", it) }
        stage?.let { put("stage", it) }
        result?.let { put("disposition", it) }
        list?.let { put("list", it.toString()) }
        put("page", page.toString())
    }

    /** Web header: "N numbers from CP lists and old databases. Interested ones also show on the Leads page." */
    fun subtitle(total: Int): String =
        "$total ${if (total == 1) "number" else "numbers"} from CP lists and old databases. Interested ones also show on the Leads page."

    /** Web list filter option: "Name (CP list)" / "Name (Kind)"; databases show just the name. */
    fun listLabel(l: CallListInfo): String = when (val k = l.kind) {
        null, "", "Database" -> l.name
        "CP" -> "${l.name} (CP list)"
        else -> "${l.name} ($k)"
    }

    /** Stage tabs: All, then only stages that have numbers (or the one chosen), in the CRM's order. */
    fun stageTabs(counts: Map<String, Int>, chosen: String?, stages: List<String> = Domain.STAGES): List<Pair<String?, Int>> =
        listOf<Pair<String?, Int>>(null to counts.values.sum()) +
            stages.filter { (counts[it] ?: 0) > 0 || it == chosen }.map { it to (counts[it] ?: 0) }

    /** Call-result chips: only results that happened (or the one chosen), in the CRM's order. */
    fun resultChips(counts: Map<String, Int>, chosen: String?): List<Pair<String, Int>> =
        Domain.DISPOSITIONS.filter { (counts[it] ?: 0) > 0 || it == chosen }.map { it to (counts[it] ?: 0) }
}
