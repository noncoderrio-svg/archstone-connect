package com.archstone.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import org.junit.Test;

/** App 1.6 strong alerts: the pure rules (push parsing, links, alarms, quiet hours, channels, permission lines). */
public class AlertsLogicTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");
    // Monday 14 Dec 2026, 1:00 pm in Pune = 07:30 UTC.
    private static final long NOW = AlertTime.parse("2026-12-14 07:30:00");
    private static final long MIN = 60_000L;

    private static Map<String, String> push(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static FollowUpAlarms.Task task(long id, long leadId, long minutesFromNow) {
        return new FollowUpAlarms.Task(id, leadId, AlertTime.toDb(NOW + minutesFromNow * MIN), "call", "Asha Rao", "Skyline", "hot");
    }

    private static AlertInfo lead(long id) {
        return new AlertInfo(AlertInfo.Kind.NEW_LEAD, id, 0, "", null, null, null, null, null, null, false);
    }

    // ---- Time ----

    @Test public void crmTimeIsUtc() {
        assertEquals(NOW, AlertTime.parse("2026-12-14T07:30:00Z"));
        assertEquals(NOW, AlertTime.parse("2026-12-14T07:30:00.000Z"));
        assertEquals("2026-12-14 07:30:00", AlertTime.toDb(NOW));
        assertEquals(13 * 60, AlertTime.minuteOfDay(NOW, IST));
        assertEquals("14 Dec, 1:00 pm", AlertTime.friendly("2026-12-14 07:30:00", IST));
        assertEquals(-1, AlertTime.parse("tomorrow"));
        assertEquals(-1, AlertTime.parse(null));
        assertEquals(-1, AlertTime.parse("2026-13-40 07:30:00"));
        assertEquals(-1, AlertTime.parse("2026-12-14T07:30:00+05:30"));
    }

    // ---- Push parsing ----

    @Test public void newLeadPushRings() {
        AlertPush.Decision d = AlertPush.decide(push("alert", "new_lead", "lead_id", "42", "title", "New lead", "sent_ms", String.valueOf(NOW - 5000)), NOW, null);
        assertTrue(d.ring);
        assertEquals(AlertInfo.Kind.NEW_LEAD, d.alert.kind);
        assertEquals(42, d.alert.leadId);
        assertEquals("/leads/42", d.alert.link());
        assertEquals("lead_42", d.alert.ringKey());
    }

    @Test public void otherPushesAreNotStrongAlerts() {
        assertNull(AlertPush.decide(push("alert", "other", "lead_id", "1"), NOW, null));
        assertNull(AlertPush.decide(push("kind", "message"), NOW, null));
        assertNull(AlertPush.decide(null, NOW, null));
    }

    @Test public void latePushIsShownButDoesNotRing() {
        AlertPush.Decision d = AlertPush.decide(push("alert", "new_lead", "lead_id", "7", "sent_ms", String.valueOf(NOW - 16 * MIN)), NOW, null);
        assertFalse(d.ring);
        assertEquals("late", d.why);
        assertTrue(AlertPush.decide(push("alert", "new_lead", "lead_id", "7", "sent_ms", String.valueOf(NOW - 14 * MIN)), NOW, null).ring);
    }

    @Test public void crmSoundOffDoesNotRing() {
        assertFalse(AlertPush.decide(push("alert", "new_lead", "lead_id", "7", "sound", "none"), NOW, null).ring);
    }

    @Test public void badNumbersAreIgnored() {
        AlertPush.Decision d = AlertPush.decide(push("alert", "new_lead", "lead_id", "", "task_id", "abc", "sent_ms", "x"), NOW, null);
        assertEquals(0, d.alert.leadId);
        assertTrue(d.ring);
        assertEquals("/leads", d.alert.link());
    }

    @Test public void followUpPushMatchesTheKeptTaskAndTitleIsCapped() {
        StringBuilder longTitle = new StringBuilder();
        for (int i = 0; i < 300; i++) longTitle.append('x');
        List<FollowUpAlarms.Task> kept = Arrays.asList(task(5, 50, -2), task(6, 60, 30));
        AlertPush.Decision d = AlertPush.decide(push("alert", "follow_up", "lead_id", "50", "task_id", "5", "kind", "followup", "title", longTitle.toString()), NOW, kept);
        assertEquals(AlertInfo.Kind.FOLLOW_UP, d.alert.kind);
        assertEquals(5, d.alert.taskId);
        assertEquals("Asha Rao", d.alert.leadName);
        assertEquals(200, d.alert.title.length());
        assertEquals("/leads/50?task=5", d.alert.link());
        assertEquals("task_5", d.alert.ringKey());
    }

    @Test public void earlyServerPushBecomesSoonWhileThePhonesAlarmIsAhead() {
        List<FollowUpAlarms.Task> kept = Collections.singletonList(task(6, 60, 30));
        AlertPush.Decision d = AlertPush.decide(push("alert", "follow_up", "lead_id", "60", "kind", "followup"), NOW, kept);
        assertEquals(AlertInfo.Kind.FOLLOW_UP_SOON, d.alert.kind);
        assertEquals(6, d.alert.taskId); // found by the lead
        // An overdue push is never downgraded.
        assertEquals(AlertInfo.Kind.FOLLOW_UP, AlertPush.decide(push("alert", "follow_up", "task_id", "6", "kind", "overdue"), NOW, kept).alert.kind);
    }

    @Test public void followUpByLeadPicksTheSoonestTask() {
        List<FollowUpAlarms.Task> kept = Arrays.asList(task(8, 70, 90), task(9, 70, -5));
        AlertPush.Decision d = AlertPush.decide(push("alert", "follow_up", "lead_id", "70"), NOW, kept);
        assertEquals(9, d.alert.taskId);
        assertEquals(AlertInfo.Kind.FOLLOW_UP, d.alert.kind);
    }

    // ---- Links, ids, text ----

    @Test public void deepLinks() {
        assertEquals("/leads/12?task=34", new AlertInfo(AlertInfo.Kind.FOLLOW_UP, 12, 34, "", null, null, null, null, null, null, false).link());
        assertEquals("/leads/12", new AlertInfo(AlertInfo.Kind.FOLLOW_UP, 12, 0, "", null, null, null, null, null, null, false).link());
        assertEquals("/followups", new AlertInfo(AlertInfo.Kind.FOLLOW_UP, 0, 34, "", null, null, null, null, null, null, false).link());
        assertEquals("/leads", lead(0).link());
        assertEquals("/leads/9", lead(9).link());
    }

    @Test public void notificationIdsNeverOverlap() {
        AlertInfo byTask = new AlertInfo(AlertInfo.Kind.FOLLOW_UP, 42, 42, "", null, null, null, null, null, null, false);
        AlertInfo byLead = new AlertInfo(AlertInfo.Kind.FOLLOW_UP, 42, 0, "", null, null, null, null, null, null, false);
        AlertInfo none = new AlertInfo(AlertInfo.Kind.FOLLOW_UP_SOON, 0, 0, "", null, null, null, null, null, null, false);
        Set3 ids = new Set3(lead(42).notificationId(), byTask.notificationId(), byLead.notificationId());
        assertEquals(3, ids.size());
        assertTrue(AlertInfo.isAlertId(lead(42).notificationId()));
        assertTrue(AlertInfo.isAlertId(none.notificationId()));
        assertFalse(AlertInfo.isAlertId((int) System.currentTimeMillis() % 1000));
        assertEquals(AlertInfo.NEW_LEAD_BASE + 5, lead(10_000_005L).notificationId());
    }

    private static final class Set3 extends HashSet<Integer> {
        Set3(int a, int b, int c) { add(a); add(b); add(c); }
    }

    @Test public void headingHidesTheNameWhenAsked() {
        AlertInfo a = new AlertInfo(AlertInfo.Kind.NEW_LEAD, 1, 0, "", "Asha Rao", "Meta Ads", "Skyline", null, "Hot", null, false);
        assertEquals("New lead: Asha Rao", a.heading(true));
        assertEquals("New lead", a.heading(false));
        assertEquals("Meta Ads · Skyline", a.line());
        assertTrue(a.hot());
        AlertInfo f = new AlertInfo(AlertInfo.Kind.FOLLOW_UP_SOON, 1, 2, "", " ", null, "Skyline", "site_visit", null, null, false);
        assertEquals("Follow-up soon", f.heading(true));
        assertEquals("Site visit · Skyline", AlertNotifier.bodyText(f));
        assertEquals("Call now while they are interested.", AlertNotifier.bodyText(lead(1)));
    }

    @Test public void withLeadKeepsWhatTheCrmDidNotSend() {
        AlertInfo a = new AlertInfo(AlertInfo.Kind.NEW_LEAD, 1, 0, "", "Old", "Web", null, null, null, null, false).withLead("Asha", null, "Skyline", "");
        assertEquals("Asha", a.leadName);
        assertEquals("Web", a.source);
        assertEquals("Skyline", a.project);
    }

    @Test public void ringScreenHelpers() {
        assertEquals("AR", AlertActivity.initials(" asha  rao kumar "));
        assertEquals("+91 98765 43210", AlertActivity.dialable(" +91 98765 43210 "));
        assertNull(AlertActivity.dialable("98XXXXXX10"));
        assertNull(AlertActivity.dialable("98******10"));
        assertNull(AlertActivity.dialable("12345"));
        assertNull(AlertActivity.dialable(null));
    }

    // ---- Ring rules ----

    @Test public void quietHoursRunPastMidnightAndHotLeadsStillRing() {
        AlertSettings s = new AlertSettings();
        s.quietEnabled = true;
        s.quietStart = 21 * 60;
        s.quietEnd = 8 * 60;
        long elevenPm = AlertTime.parse("2026-12-14 17:30:00"); // 11:00 pm IST
        long noon = AlertTime.parse("2026-12-14 06:30:00"); // 12:00 pm IST
        assertTrue(AlertSettings.QuietHours.isQuiet(s, elevenPm, IST));
        assertFalse(AlertSettings.QuietHours.isQuiet(s, noon, IST));
        assertTrue(AlertSettings.QuietHours.shouldRing(s, elevenPm, true, IST));
        s.hotRingsInQuiet = false;
        assertFalse(AlertSettings.QuietHours.shouldRing(s, elevenPm, true, IST));
        s.quietEnabled = false;
        assertTrue(AlertSettings.QuietHours.shouldRing(s, elevenPm, false, IST));
    }

    @Test public void sameLeadDoesNotRingTwiceWithinThreeMinutes() {
        AlertSettings s = new AlertSettings();
        assertTrue(AlertNotifier.shouldRing(lead(1), true, s, NOW, 0, IST));
        assertFalse(AlertNotifier.shouldRing(lead(1), true, s, NOW, NOW - 2 * MIN, IST));
        assertTrue(AlertNotifier.shouldRing(lead(1), true, s, NOW, NOW - 3 * MIN, IST));
        assertFalse(AlertNotifier.shouldRing(lead(1), false, s, NOW, 0, IST));
        AlertInfo test = new AlertInfo(AlertInfo.Kind.NEW_LEAD, 1, 0, "", null, null, null, null, null, null, true);
        assertTrue(AlertNotifier.shouldRing(test, false, s, NOW, NOW, IST));
    }

    // ---- Alarms ----

    @Test public void earlyReminderAndDueTimeAreBothSet() {
        AlertSettings s = new AlertSettings();
        List<FollowUpAlarms.Planned> plan = FollowUpAlarms.Planner.plan(Collections.singletonList(task(1, 10, 60)), NOW, s);
        assertEquals(2, plan.size());
        assertTrue(plan.get(0).soon);
        assertEquals(NOW + 55 * MIN, plan.get(0).atMs);
        assertEquals(NOW + 60 * MIN, plan.get(1).atMs);
        assertNotEquals(plan.get(0).requestCode(), plan.get(1).requestCode());
    }

    @Test public void pastTimesAreSkippedAndKindsCanBeSwitchedOff() {
        AlertSettings s = new AlertSettings();
        List<FollowUpAlarms.Planned> plan = FollowUpAlarms.Planner.plan(Arrays.asList(task(1, 10, 3), task(2, 20, -30)), NOW, s);
        assertEquals(1, plan.size());
        assertFalse(plan.get(0).soon);
        s.minutesBefore = 0;
        assertEquals(1, FollowUpAlarms.Planner.plan(Collections.singletonList(task(1, 10, 60)), NOW, s).size());
        s.atDueTime = false;
        assertTrue(FollowUpAlarms.Planner.plan(Collections.singletonList(task(1, 10, 60)), NOW, s).isEmpty());
    }

    @Test public void beyondTheHorizonAndCappedSoonestFirst() {
        AlertSettings s = new AlertSettings();
        assertTrue(FollowUpAlarms.Planner.plan(Collections.singletonList(task(1, 10, 8 * 24 * 60L)), NOW, s).isEmpty());
        List<FollowUpAlarms.Task> many = new ArrayList<>();
        for (long i = 1; i <= 100; i++) many.add(task(i, i, 10 + i * 30));
        List<FollowUpAlarms.Planned> plan = FollowUpAlarms.Planner.plan(many, NOW, s);
        assertEquals(FollowUpAlarms.Planner.MAX_ALARMS, plan.size());
        for (int i = 1; i < plan.size(); i++) assertTrue(plan.get(i - 1).atMs <= plan.get(i).atMs);
        HashSet<Integer> codes = new HashSet<>();
        for (FollowUpAlarms.Planned p : plan) codes.add(p.requestCode());
        assertEquals(plan.size(), codes.size());
    }

    @Test public void duplicatesAreSetOnceAndOldCodesCancelled() {
        AlertSettings s = new AlertSettings();
        s.minutesBefore = 0;
        List<FollowUpAlarms.Planned> plan = FollowUpAlarms.Planner.plan(Arrays.asList(task(1, 10, 60), task(1, 10, 90)), NOW, s);
        assertEquals(1, plan.size());
        assertEquals(NOW + 60 * MIN, plan.get(0).atMs);
        HashSet<Integer> previous = new HashSet<>(Arrays.asList(plan.get(0).requestCode(), 999));
        assertEquals(Collections.singleton(999), FollowUpAlarms.Planner.toCancel(previous, plan));
    }

    @Test public void alarmAlertCarriesTheTask() {
        AlertInfo a = FollowUpAlarms.alertFor(task(3, 30, 60), true);
        assertEquals(AlertInfo.Kind.FOLLOW_UP_SOON, a.kind);
        assertEquals("/leads/30?task=3", a.link());
        assertEquals("task_3", a.ringKey());
    }

    @Test public void broadcastSyncIsLimitedToOncePerMinute() {
        assertTrue(FollowUpSync.allowedAfter(0, NOW));
        assertFalse(FollowUpSync.allowedAfter(NOW - 30_000, NOW));
        assertTrue(FollowUpSync.allowedAfter(NOW - 60_000, NOW));
        assertTrue(FollowUpSync.allowedAfter(NOW + 60_000, NOW)); // clock set back
    }

    // ---- Channels and sounds ----

    @Test public void channelIdsFollowSoundVibrationAndDnd() {
        AlertSettings s = new AlertSettings();
        List<AlertChannels.Spec> specs = AlertChannels.specs(s, false);
        assertEquals("lead_urgent_v3_chime_v_n", specs.get(0).id);
        assertEquals("followup_due_v3_bell_v_n", specs.get(1).id);
        assertEquals(AlertChannels.QUIET, specs.get(2).id);
        s.leadSound = "glow";
        s.vibrate = false;
        assertEquals("lead_urgent_v3_glow_n_d", AlertChannels.leadSpec(s, true).id);
        s.leadSound = "nonsense";
        assertEquals("lead_urgent_v3_chime_n_n", AlertChannels.leadSpec(s, false).id);
        List<String> stale = AlertChannels.stale(Arrays.asList("lead_urgent_v3_pop_v_n", "followup_due_v3_bell_v_n", "alerts_v2", AlertChannels.QUIET),
            AlertChannels.specs(new AlertSettings(), false));
        assertEquals(Collections.singletonList("lead_urgent_v3_pop_v_n"), stale);
    }

    @Test public void crmSoundChoices() {
        assertEquals("glow", AlertSettings.Sounds.fromChoice("builtin:glow", "chime"));
        assertEquals("chime", AlertSettings.Sounds.fromChoice("upload:3", "chime"));
        assertEquals("chime", AlertSettings.Sounds.fromChoice("builtin:nope", "chime"));
        assertNull(AlertSettings.Sounds.fromChoice("none", "chime"));
        assertNull(AlertSettings.Sounds.fromChoice(null, "chime"));
    }

    // ---- Permission lines ----

    @Test public void permissionLinesByPhone() {
        List<AlertPermissions.Item> pixel12 = AlertPermissions.items(31, "Google");
        assertEquals(AlertPermissions.Key.EXACT_ALARM, pixel12.get(0).key);
        for (AlertPermissions.Item i : pixel12) assertNotEquals(AlertPermissions.Key.AUTOSTART, i.key);
        List<AlertPermissions.Item> xiaomi10 = AlertPermissions.items(29, " Xiaomi ");
        assertEquals(AlertPermissions.Key.FULL_SCREEN, xiaomi10.get(0).key);
        boolean autostart = false;
        for (AlertPermissions.Item i : xiaomi10) if (i.key == AlertPermissions.Key.AUTOSTART) { autostart = true; assertTrue(i.optional); }
        assertTrue(autostart);
        for (int i = 1; i < xiaomi10.size(); i++) assertTrue(xiaomi10.get(i - 1).order < xiaomi10.get(i).order);
        assertEquals(AlertPermissions.Key.DO_NOT_DISTURB, AlertPermissions.keyOf("do_not_disturb"));
        assertNull(AlertPermissions.keyOf("camera"));
        assertEquals(9, AlertPermissions.safeVolume(15));
        assertEquals(1, AlertPermissions.safeVolume(0));
    }
}
