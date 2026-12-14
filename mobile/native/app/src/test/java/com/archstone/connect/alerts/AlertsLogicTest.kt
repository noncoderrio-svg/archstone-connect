package com.archstone.connect.alerts

import android.app.NotificationManager
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.FollowupsResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class AlarmPlannerTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    // Monday 14 Dec 2026, 1:00 pm in Pune.
    private val now = Instant.parse("2026-12-14T07:30:00Z")
    private fun task(id: Long, minutesFromNow: Long) = AlarmTask(id, leadId = id * 10, dueAt = CrmTime.toDb(now.plus(Duration.ofMinutes(minutesFromNow))), type = "call")

    @Test fun earlyReminderAndDueTimeAreBothSet() {
        val plan = AlarmPlanner.plan(listOf(task(1, 60)), now, AlertSettings(minutesBefore = 5))
        assertEquals(2, plan.size)
        assertTrue(plan[0].soon)
        assertEquals(now.plus(Duration.ofMinutes(55)), plan[0].at)
        assertEquals(now.plus(Duration.ofMinutes(60)), plan[1].at)
        assertFalse(plan[1].soon)
    }

    @Test fun dueTimeFromTheCrmIsUtcSoIstShowsHalfPastHour() {
        // The CRM stores 08:30 UTC = 2:00 pm India time; the alarm is at that instant whatever the phone's zone.
        val t = AlarmTask(9, dueAt = "2026-12-14 08:30:00")
        val at = AlarmPlanner.plan(listOf(t), now, AlertSettings(minutesBefore = 0)).single().at
        assertEquals(14, at.atZone(ist).hour)
        assertEquals(0, at.atZone(ist).minute)
    }

    @Test fun pastTimesAreSkipped() {
        // Due in 3 min: the 5-min-early reminder is already past; only the due alarm stays. Overdue: nothing.
        val plan = AlarmPlanner.plan(listOf(task(1, 3), task(2, -30)), now, AlertSettings(minutesBefore = 5))
        assertEquals(listOf(1L), plan.map { it.task.id })
        assertFalse(plan.single().soon)
    }

    @Test fun settingsSwitchKindsOff() {
        assertEquals(1, AlarmPlanner.plan(listOf(task(1, 60)), now, AlertSettings(minutesBefore = 0)).size)
        assertEquals(1, AlarmPlanner.plan(listOf(task(1, 60)), now, AlertSettings(atDueTime = false)).size)
        assertTrue(AlarmPlanner.plan(listOf(task(1, 60)), now, AlertSettings(minutesBefore = 0, atDueTime = false)).isEmpty())
    }

    @Test fun beyondTheHorizonWaitsForALaterSync() {
        assertTrue(AlarmPlanner.plan(listOf(task(1, 8 * 24 * 60L)), now, AlertSettings()).isEmpty())
    }

    @Test fun soonestFirstCappedAndUniqueCodes() {
        val many = (1L..100L).map { task(it, 10 + it * 30) }
        val plan = AlarmPlanner.plan(many, now, AlertSettings(minutesBefore = 5))
        assertEquals(AlarmPlanner.MAX_ALARMS, plan.size)
        assertEquals(plan.sortedBy { it.at }, plan)
        assertEquals(plan.size, plan.map { it.requestCode }.toSet().size)
    }

    @Test fun duplicatesFromTodayAndUpcomingCountOnce() {
        val plan = AlarmPlanner.plan(listOf(task(1, 60), task(1, 60)), now, AlertSettings(minutesBefore = 0))
        assertEquals(1, plan.size)
    }

    @Test fun doneOrMovedTasksAreCancelled() {
        val before = AlarmPlanner.plan(listOf(task(1, 60), task(2, 90)), now, AlertSettings())
        val after = AlarmPlanner.plan(listOf(task(2, 90)), now, AlertSettings())
        val cancel = AlarmPlanner.toCancel(before.map { it.requestCode }.toSet(), after)
        assertEquals(before.filter { it.task.id == 1L }.map { it.requestCode }.toSet(), cancel)
    }

    @Test fun followupsResponseBecomesAlarmTasks() {
        val json = """{"tasks":[
            {"id":5,"lead_id":12,"type":"call","due_at":"2026-12-14 09:00:00","lead_name":"Ravi Kumar","temperature":"hot","project_name":"Skyline","phone":"+91 98xxxx"},
            {"id":6,"lead_id":13,"type":"meeting","due_at":null},
            {"id":7,"lead_id":14,"type":"call","due_at":"2026-12-14 10:00:00","completed_at":"2026-12-14 07:00:00"}
        ],"counts":{"overdue":0,"today":3,"upcoming":0}}"""
        val tasks = CrmJson.decodeFromString(FollowupsResponse.serializer(), json).tasks.mapNotNull(AlarmTask::of)
        assertEquals(listOf(5L), tasks.map { it.id })
        assertEquals("Ravi Kumar", tasks[0].leadName)
        assertEquals(12L, tasks[0].leadId)
    }
}

class QuietHoursTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(hhmm: String) = java.time.LocalDateTime.parse("2026-12-14T$hhmm").atZone(ist).toInstant()
    private val night = AlertSettings(quietEnabled = true, quietStart = 21 * 60, quietEnd = 8 * 60)

    @Test fun overMidnight() {
        assertTrue(QuietHours.isQuiet(night, at("22:15"), ist))
        assertTrue(QuietHours.isQuiet(night, at("02:00"), ist))
        assertTrue(QuietHours.isQuiet(night, at("07:59"), ist))
        assertFalse(QuietHours.isQuiet(night, at("08:00"), ist))
        assertFalse(QuietHours.isQuiet(night, at("13:00"), ist))
    }

    @Test fun sameDayWindowAndOff() {
        val lunch = AlertSettings(quietEnabled = true, quietStart = 13 * 60, quietEnd = 14 * 60)
        assertTrue(QuietHours.isQuiet(lunch, at("13:30"), ist))
        assertFalse(QuietHours.isQuiet(lunch, at("14:00"), ist))
        assertFalse(QuietHours.isQuiet(night.copy(quietEnabled = false), at("23:00"), ist))
        assertFalse(QuietHours.isQuiet(night.copy(quietStart = 600, quietEnd = 600), at("10:00"), ist))
    }

    @Test fun hotLeadsRingWhenChosen() {
        assertTrue(QuietHours.shouldRing(night, at("23:00"), hot = true, zone = ist))
        assertFalse(QuietHours.shouldRing(night, at("23:00"), hot = false, zone = ist))
        assertFalse(QuietHours.shouldRing(night.copy(hotRingsInQuiet = false), at("23:00"), hot = true, zone = ist))
        assertTrue(QuietHours.shouldRing(night, at("12:00"), hot = false, zone = ist))
    }

    @Test fun labels() {
        assertEquals("9 pm", QuietHours.label(21 * 60))
        assertEquals("12 am", QuietHours.label(0))
        assertEquals("7:30 am", QuietHours.label(7 * 60 + 30))
    }
}

class AlertChannelsTest {
    @Test fun strongChannelsRingOnTheAlarmStream() {
        val s = AlertSettings()
        val lead = AlertChannels.leadSpec(s, dndGranted = false)
        val follow = AlertChannels.followUpSpec(s, dndGranted = false)
        listOf(lead, follow).forEach {
            assertEquals(NotificationManager.IMPORTANCE_HIGH, it.importance)
            assertTrue(it.alarmUsage)
            assertTrue(it.vibration!!.size > 3)
            assertFalse(it.bypassDnd)
        }
        assertEquals("chime", lead.sound)
        assertEquals("bell", follow.sound)
        assertEquals("New lead — urgent", lead.name)
        assertEquals("Follow-up due", follow.name)
        assertNull(AlertChannels.quietSpec.sound)
    }

    @Test fun dndOnlyWhenGrantedAndNewIdsForNewChoices() {
        val s = AlertSettings()
        val plain = AlertChannels.leadSpec(s, false)
        val dnd = AlertChannels.leadSpec(s, true)
        assertTrue(dnd.bypassDnd)
        assertNotEquals(plain.id, dnd.id)
        assertNotEquals(plain.id, AlertChannels.leadSpec(s.copy(leadSound = "bell"), false).id)
        assertNotEquals(plain.id, AlertChannels.leadSpec(s.copy(vibrate = false), false).id)
        assertNull(AlertChannels.leadSpec(s.copy(vibrate = false), false).vibration)
        // An unknown sound key falls back to the default instead of a broken channel.
        assertEquals("chime", AlertChannels.leadSpec(s.copy(leadSound = "nope"), false).sound)
    }

    @Test fun staleChannelsAreOursOnly() {
        val wanted = AlertChannels.specs(AlertSettings(), false)
        val existing = listOf("lead_urgent_v3_bell_v_n", wanted[0].id, "new_leads_v2", "followup_due_v3_ping_v_n", "callsync")
        assertEquals(listOf("lead_urgent_v3_bell_v_n", "followup_due_v3_ping_v_n"), AlertChannels.stale(existing, wanted))
    }

    @Test fun crmChoicesMapToRingableSounds() {
        assertEquals("bell", AlertSounds.fromChoice("builtin:bell", "chime"))
        assertEquals("chime", AlertSounds.fromChoice("upload:4", "chime"))
        assertEquals("chime", AlertSounds.fromChoice("none", "chime"))
        assertEquals("chime", AlertSounds.fromChoice("builtin:unknown", "chime"))
    }
}

class AlertPushTest {
    private val now = 1_800_000_000_000L
    private fun push(vararg p: Pair<String, String>) = mapOf(
        "title" to "New lead: Ravi", "body" to "Open Archstone Connect for details.", "link" to "/leads/42", "kind" to "new_lead",
        "sound" to "builtin:chime", "volume" to "70", "alert" to "new_lead", "lead_id" to "42", "sent_ms" to now.toString(),
    ) + p

    @Test fun newLeadRings() {
        val d = AlertPush.decide(push(), now + 2_000)!!
        assertTrue(d.ring)
        assertEquals(AlertKind.NewLead, d.alert.kind)
        assertEquals(42L, d.alert.leadId)
        assertEquals("/leads/42", d.alert.link)
    }

    @Test fun followUpAndOther() {
        val f = AlertPush.decide(push("alert" to "follow_up", "kind" to "overdue", "lead_id" to ""), now)!!
        assertEquals(AlertKind.FollowUp, f.alert.kind)
        assertEquals(0L, f.alert.leadId)
        assertEquals("/followups", f.alert.link)
        assertNull(AlertPush.decide(push("alert" to "other"), now))
        // An older server without the new fields: handled by the app's normal notification.
        assertNull(AlertPush.decide(mapOf("title" to "x", "kind" to "new_lead"), now))
    }

    @Test fun latePushOrSoundOffDoesNotRing() {
        assertFalse(AlertPush.decide(push(), now + AlertPush.STALE_MS + 1)!!.ring)
        assertFalse(AlertPush.decide(push("sound" to "none"), now)!!.ring)
        // A junk lead id is ignored, never trusted.
        assertEquals(0L, AlertPush.decide(push("lead_id" to "12; drop"), now)!!.alert.leadId)
    }

    @Test fun lockScreenTextHidesTheName() {
        val a = AlertInfo(AlertKind.NewLead, leadId = 1, leadName = "Ravi Kumar", source = "Meta Ads", project = "Skyline")
        assertEquals("New lead", a.heading(withName = false))
        assertEquals("New lead: Ravi Kumar", a.heading(withName = true))
        assertEquals("Meta Ads · Skyline", a.line)
        assertNotEquals(a.notificationId, a.copy(kind = AlertKind.FollowUp, taskId = 1).notificationId)
        assertNotEquals(a.ringKey, a.copy(kind = AlertKind.FollowUp, taskId = 9).ringKey)
    }
}

class AlertPushDedupTest {
    private val now = 1_800_000_000_000L
    private fun db(ms: Long) = CrmTime.toDb(Instant.ofEpochMilli(ms))
    private fun push(vararg p: Pair<String, String>) = mapOf(
        "title" to "Follow-up due: Call back", "link" to "/leads/42?task=7", "kind" to "followup", "alert" to "follow_up",
        "lead_id" to "42", "sent_ms" to now.toString(),
    ) + p

    @Test fun pushAndLocalAlarmForOneTaskAreOneAlert() {
        val kept = listOf(AlarmTask(id = 7, leadId = 42, dueAt = db(now + 10 * 60_000), type = "Call back"))
        val d = AlertPush.decide(push("task_id" to "7"), now, kept)!!
        val local = FollowUpAlarms.alertFor(kept[0], soon = false)
        assertEquals(local.notificationId, d.alert.notificationId)
        assertEquals(local.ringKey, d.alert.ringKey)
        // Its own alarm is still ahead, so the server's early push is only the quiet reminder (no full screen).
        assertEquals(AlertKind.FollowUpSoon, d.alert.kind)
    }

    @Test fun olderServerWithoutTaskIdUsesTheKeptTask() {
        val kept = listOf(
            AlarmTask(id = 9, leadId = 42, dueAt = db(now + 60 * 60_000)),
            AlarmTask(id = 7, leadId = 42, dueAt = db(now + 5 * 60_000)),
            AlarmTask(id = 3, leadId = 99, dueAt = db(now + 1 * 60_000)),
        )
        val d = AlertPush.decide(push(), now, kept)!!
        assertEquals(7L, d.alert.taskId)
        assertEquals("task_7", d.alert.ringKey)
    }

    @Test fun overdueTasksStaySeparate() {
        val a = AlertPush.decide(push("kind" to "overdue", "lead_id" to "42", "task_id" to "31"), now)!!
        val b = AlertPush.decide(push("kind" to "overdue", "lead_id" to "43", "task_id" to "32"), now)!!
        assertEquals(AlertKind.FollowUp, a.alert.kind)
        assertNotEquals(a.alert.notificationId, b.alert.notificationId)
        assertNotEquals(a.alert.ringKey, b.alert.ringKey)
    }

    @Test fun taskAndLeadIdsNeverShareANotification() {
        val byTask = AlertInfo(AlertKind.FollowUp, leadId = 5, taskId = 42)
        val byLead = AlertInfo(AlertKind.FollowUp, leadId = 42)
        val lead = AlertInfo(AlertKind.NewLead, leadId = 42)
        assertEquals(3, setOf(byTask.notificationId, byLead.notificationId, lead.notificationId).size)
        listOf(byTask, byLead, lead, AlertInfo(AlertKind.FollowUp)).forEach { assertTrue(AlertInfo.isAlertId(it.notificationId)) }
    }
}

class AlertPermissionCatalogTest {
    @Test fun perAndroidVersionAndBrand() {
        val old = AlertPermissionCatalog.items(sdk = 29, manufacturer = "samsung").map { it.key }
        assertFalse(AlertPermKey.ExactAlarm in old)
        assertFalse(AlertPermKey.Autostart in old)
        assertTrue(AlertPermKey.FullScreen in old)
        val xiaomi = AlertPermissionCatalog.items(sdk = 34, manufacturer = "Xiaomi").map { it.key }
        assertEquals(
            listOf(AlertPermKey.ExactAlarm, AlertPermKey.FullScreen, AlertPermKey.DoNotDisturb, AlertPermKey.Battery, AlertPermKey.Autostart, AlertPermKey.AlarmVolume),
            xiaomi,
        )
        assertTrue(AlertPermissionCatalog.items(34, "vivo").first { it.key == AlertPermKey.Autostart }.why.contains("i Manager"))
    }

    @Test fun onlyDndIsOptionalAndEveryLineExplainsWhy() {
        val items = AlertPermissionCatalog.items(sdk = 35, manufacturer = "oppo")
        assertEquals(listOf(AlertPermKey.DoNotDisturb), items.filter { it.optional }.map { it.key })
        items.forEach { assertTrue(it.why.length > 15) }
    }

    @Test fun safeAlarmVolumeNeverMax() {
        assertEquals(4, AlertPermissionChecker.safeVolume(7))
        assertEquals(9, AlertPermissionChecker.safeVolume(15))
        assertEquals(1, AlertPermissionChecker.safeVolume(1))
        assertTrue(AlertPermissionChecker.safeVolume(15) < 15)
    }
}
