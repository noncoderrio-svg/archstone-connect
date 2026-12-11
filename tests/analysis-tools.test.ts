// Shared analysis tools (server/services/analysis): totals on a seeded day, the person's lead scope, masked phone numbers,
// capped lists, spend only for admins, and the tool definitions themselves (read-only, checked arguments).
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('analysis');
let h: Harness;
let tools: typeof import('../server/services/analysis/index.ts');
let common: typeof import('../server/services/analysis/common.ts');
let auth: typeof import('../server/auth.ts');
let toolBase: typeof import('../server/services/aiExec/toolBase.ts');

const istDay = (offset: number) => new Date(Date.now() + 330 * 60000 + offset * 86400000).toISOString().slice(0, 10);
// The seeded day is in the past, so the demo data made "now" never falls inside it.
const D = istDay(-10);
const D1 = istDay(-11);
const D2 = istDay(-12);
let seed = 9300000000;
let project = 0;
const ids: Record<string, number> = {};
const phones: Record<string, string> = {};

const user = (who: string) => auth.userById(h.ids[who])!;
function insert(table: string, row: Record<string, string | number | null>) {
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO ${table}(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
function addLead(key: string, fields: Record<string, string | number | null>) {
  const phone = `+91${seed++}`;
  phones[key] = phone;
  ids[key] = insert('leads', { name: `Analysis ${key}`, phone, source: 'Website', project_id: project, temperature: 'Cold', ...fields });
  return ids[key];
}
let device = 0;
function phoneCall(userId: number, leadId: number, when: string, extra: Record<string, string | number | null> = {}) {
  if (!device) device = insert('call_devices', { user_id: userId, device_key: 'dev-analysis', token_hash: 'hash-analysis', token_expires_at: '2099-01-01 00:00:00' });
  return insert('phone_calls', {
    user_id: userId, device_id: device, phone_uid: 'uid-analysis', type: 'outgoing', answered: 1, number: '+910000000000', number_raw: `${Math.random()}`,
    started_at: when, started_s: Math.floor(Date.parse(`${when.replace(' ', 'T')}Z`) / 1000), duration_seconds: 120, lead_id: leadId, ...extra,
  });
}
const runTool = (name: string, who: string, args: Record<string, unknown> = {}): any => {
  const t = tools.ANALYSIS_TOOLS.find((x) => x.name === name)!;
  return t.run(user(who), t.args.parse(args));
};

before(async () => {
  h = await startHarness(dir);
  tools = await import('../server/services/analysis/index.ts');
  common = await import('../server/services/analysis/common.ts');
  auth = await import('../server/auth.ts');
  toolBase = await import('../server/services/aiExec/toolBase.ts');
  await h.addUser('mgr', 'sourcing_manager');
  await h.addUser('ana', 'telecaller');
  await h.addUser('ben', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id IN (?, ?)', h.ids.mgr, h.ids.ana, h.ids.ben);
  const { setSetting } = await import('../server/db.ts');
  setSetting('mask_phone_roles', []);

  project = insert('projects', { name: 'Analysis Heights', location: 'Test' });
  const unit = (n: string, configuration: string, status = 'Available') => insert('units', { project_id: project, tower: 'A', floor: 1, number: n, configuration, status });
  unit('101', '2 BHK'); unit('102', '2 BHK'); unit('103', '2 BHK');
  const sold = unit('104', '2 BHK', 'Booked');
  unit('105', '3 BHK'); unit('106', '3 BHK');

  // The seeded day D (all times UTC; 05:00 UTC is 10:30 in India).
  const L1 = addLead('L1', { owner_id: h.ids.ana, source: 'Meta Ads', utm_campaign: 'Diwali Blast', adset: 'Mumbai 25-45', ad: 'Video A', stage: 'Booked', configuration: '2 BHK', created_at: `${D} 05:00:00` });
  const L2 = addLead('L2', { owner_id: h.ids.ana, source: 'Meta Ads', utm_campaign: 'Diwali Blast', adset: 'Mumbai 25-45', ad: 'Video B', stage: 'Qualified', configuration: '2 BHK',
    last_disposition: 'Interested', last_activity_at: `${D} 07:30:00`, created_at: `${D} 05:00:00` });
  addLead('L3', { owner_id: h.ids.ben, source: 'Google Ads', utm_campaign: 'Search Brand', stage: 'Not Contacted', configuration: '3 BHK', created_at: `${D} 05:00:00` });
  const L4 = addLead('L4', { owner_id: h.ids.ben, source: 'Website', stage: 'Lost', lost_reason: 'Budget mismatch', created_at: `${D} 05:00:00` });
  // Called 3 minutes after it came in, connected for 2 minutes; a visit done and a booking of 85 lakhs.
  phoneCall(h.ids.ana, L1, `${D} 05:03:00`);
  insert('site_visits', { lead_id: L1, project_id: project, host_id: h.ids.ana, scheduled_at: `${D} 09:00:00`, status: 'Completed', otp: '111111', created_at: `${D} 05:30:00` });
  insert('bookings', { lead_id: L1, unit_id: sold, amount_lakhs: 85, created_at: `${D} 10:00:00` });
  // A CRM call two and a half hours late, connected for a minute.
  insert('calls', { lead_id: L2, user_id: h.ids.ana, provider_id: 'analysis-1', status: 'completed', duration_seconds: 60, created_at: `${D} 07:30:00` });
  // An outgoing call nobody answered, ten minutes in; then the lead was marked lost.
  phoneCall(h.ids.ben, L4, `${D} 05:10:00`, { answered: 0, duration_seconds: 0 });
  insert('activities', { lead_id: L4, type: 'stage', title: 'Stage: Contacted → Lost', body: 'Budget mismatch', actor_id: h.ids.ben, created_at: `${D} 08:00:00` });

  // The day before, for the comparison.
  addLead('L5', { owner_id: h.ids.ana, source: 'Meta Ads', utm_campaign: 'Diwali Blast', stage: 'Contacted', created_at: `${D1} 05:00:00` });

  // Spend: typed in for Meta Ads on this project, synced Meta insights with the campaign id, nothing for Google Ads.
  insert('ad_spend', { source: 'Meta Ads', project_id: project, spend_date: D, amount_inr: 1000, campaign: 'Diwali Blast' });
  insert('mkt_insights', { day: D, campaign_id: '120001', campaign: 'Diwali Blast', spend: 900, simulated: 0 });

  // Two leads of Ben's with the same email (long ago), and 55 uncalled leads two days before D for the caps.
  addLead('DUP1', { owner_id: h.ids.ben, name: 'Dup One', email: 'dup@analysis.test', created_at: `${istDay(-40)} 05:00:00` });
  addLead('DUP2', { owner_id: h.ids.ben, name: 'Dup Two', email: 'dup@analysis.test', created_at: `${istDay(-40)} 06:00:00` });
  for (let i = 0; i < 55; i++) addLead(`C${i}`, { owner_id: h.ids.ben, source: 'Website', created_at: `${D2} 04:${String(i % 60).padStart(2, '0')}:00` });
});
after(() => h.stop());

test('the tools are fixed, read-only, uniquely named and checked', () => {
  const names = tools.ANALYSIS_TOOLS.map((t) => t.name);
  assert.deepEqual(names, ['crm_daily_update', 'campaign_results', 'campaign_cost', 'funnel', 'telecaller_scorecard', 'speed_to_lead',
    'paid_leads_not_called', 'lost_reasons', 'period_compare', 'duplicates_overview', 'inventory_vs_demand']);
  assert.equal(new Set(names).size, names.length);
  for (const t of tools.ANALYSIS_TOOLS) {
    assert.equal(t.kind, 'read');
    assert.match(t.name, /^[a-z][a-z0-9_]{0,63}$/);
    assert.ok(t.label && t.description.length > 40, t.name);
    assert.equal(typeof t.run, 'function');
  }
  const daily = tools.ANALYSIS_TOOLS[0];
  assert.throws(() => daily.args.parse({ from: '2026-02-30' }));
  assert.throws(() => daily.args.parse({ from: "2026-01-01' OR 1=1" }));
  assert.throws(() => runTool('funnel', 'admin', { from: D, to: D1 }), /on or before/);
  assert.throws(() => runTool('funnel', 'admin', { from: istDay(-400), to: istDay(0) }), /at most 366/);
});

test('who may use which tool follows the same permission and feature rules as the assistant', () => {
  const s = { tools: {} };
  const tool = (n: string) => tools.ANALYSIS_TOOLS.find((t) => t.name === n)!;
  assert.equal(toolBase.toolAllowed(user('mgr'), tool('campaign_cost'), s), null);
  assert.match(String(toolBase.toolAllowed(user('ana'), tool('campaign_results'), s)), /permission/);
  assert.equal(toolBase.toolAllowed(user('ana'), tool('crm_daily_update'), s), null);
  assert.equal(toolBase.toolAllowed(user('ana'), tool('speed_to_lead'), s), null);
});

test('crm_daily_update: team totals for a manager or admin, own work only for a telecaller', () => {
  const r = runTool('crm_daily_update', 'admin', { from: D, to: D });
  assert.equal(r.scope, 'team');
  assert.deepEqual(r.period, { from: D, to: D, days: 1 });
  assert.equal(r.totals.new_leads, 4);
  assert.deepEqual(Object.fromEntries(r.new_leads_by_source.map((x: any) => [x.source, x.leads])), { 'Meta Ads': 2, 'Google Ads': 1, Website: 1 });
  assert.equal(r.totals.calls_made, 3);
  assert.equal(r.totals.connected_calls, 2);
  assert.equal(r.totals.talk_minutes, 3);
  assert.equal(r.totals.site_visits_scheduled, 1);
  assert.equal(r.totals.site_visits_done, 1);
  assert.equal(r.totals.bookings, 1);
  assert.equal(r.totals.booking_value_lakhs, 85);
  assert.equal(r.totals.called_late, 1);
  assert.equal(r.totals.still_not_called, 1);
  assert.equal(r.totals.not_called_within_1_hour, 2);
  assert.equal(r.still_not_called.rows[0].lead_id, ids.L3);
  const ana = r.per_person.rows.find((p: any) => p.user_id === h.ids.ana);
  assert.equal(ana.calls_made, 2);
  assert.equal(ana.new_leads, 2);
  assert.equal(ana.bookings, 1);

  const own = runTool('crm_daily_update', 'ana', { from: D, to: D });
  assert.equal(own.scope, 'self');
  assert.equal(own.totals.new_leads, 2);
  assert.equal(own.totals.calls_made, 2);
  assert.equal(own.totals.still_not_called, 0, "Ben's uncalled lead is not Ana's");
  assert.deepEqual(own.per_person.rows.map((p: any) => p.user_id), [h.ids.ana]);
});

test('phone numbers are masked in every list', () => {
  const r = runTool('crm_daily_update', 'admin', { from: D, to: D });
  const line = r.still_not_called.rows[0];
  assert.notEqual(line.phone, phones.L3);
  assert.match(line.phone, /••••/);
  assert.ok(line.phone.endsWith(phones.L3.slice(-3)));
  const paid = runTool('paid_leads_not_called', 'admin', { from: D, to: D });
  const text = JSON.stringify([r, paid, runTool('speed_to_lead', 'admin', { from: D2, to: D2 })]);
  for (const p of Object.values(phones)) assert.ok(!text.includes(p), `full number ${p} leaked`);
  assert.ok(!text.includes('dup@analysis.test'));
});

test('campaign_results: exact names, stored Meta campaign ids and outcomes', () => {
  const r = runTool('campaign_results', 'admin', { from: D, to: D, project_id: project });
  assert.equal(r.totals.leads, 4);
  const diwali = r.groups.rows.find((g: any) => g.campaign === 'Diwali Blast');
  assert.equal(diwali.source, 'Meta Ads');
  assert.equal(diwali.meta_campaign_id, '120001');
  assert.equal(diwali.leads, 2);
  assert.equal(diwali.contacted, 2);
  assert.equal(diwali.qualified, 2);
  assert.equal(diwali.site_visits_done, 1);
  assert.equal(diwali.bookings, 1);
  assert.equal(diwali.booking_value_lakhs, 85);
  assert.equal(diwali.avg_minutes_to_first_call, 77);
  const ads = runTool('campaign_results', 'admin', { from: D, to: D, project_id: project, level: 'ad', campaign: 'diwali' });
  assert.deepEqual(ads.groups.rows.map((g: any) => g.ad).sort(), ['Video A', 'Video B']);
  assert.equal(ads.groups.rows[0].adset, 'Mumbai 25-45');
});

test('campaign_cost: cost per result from stored spend, missing spend said plainly, admins only', () => {
  const r = runTool('campaign_cost', 'admin', { from: D, to: D, project_id: project });
  assert.equal(r.spend_visible, true);
  const meta = r.by_source.find((s: any) => s.source === 'Meta Ads');
  assert.equal(meta.spend_inr, 1000);
  assert.equal(meta.spend_from, 'ad_spend');
  assert.equal(meta.cost_per_lead_inr, 500);
  assert.equal(meta.cost_per_qualified_inr, 500);
  assert.equal(meta.cost_per_site_visit_inr, 1000);
  assert.equal(meta.cost_per_booking_inr, 1000);
  const google = r.by_source.find((s: any) => s.source === 'Google Ads');
  assert.equal(google.spend_inr, null);
  assert.ok(r.notes.some((n: string) => /No spend stored for Google Ads/.test(n)));
  assert.equal(r.totals.spend_inr, 1000);
  assert.equal(r.totals.cost_per_lead_inr, 250);

  const hidden = runTool('campaign_cost', 'mgr', { from: D, to: D, project_id: project });
  assert.equal(hidden.spend_visible, false);
  assert.ok(!JSON.stringify(hidden).includes('spend_inr'));
  assert.equal(hidden.totals.leads, 4, 'the manager sees the team leads');
});

test('funnel: reached steps and conversion', () => {
  const r = runTool('funnel', 'admin', { from: D, to: D, project_id: project });
  assert.deepEqual(r.overall.reached, { leads: 4, contacted: 3, qualified: 2, site_visit_scheduled: 1, site_visit_done: 1, booked: 1 });
  assert.equal(r.overall.percent_of_leads.booked, 25);
  assert.equal(r.overall.step_conversion_percent.qualified, 66.7);
  assert.equal(r.overall.dropped.lost, 1);
  const byOwner = runTool('funnel', 'admin', { from: D, to: D, project_id: project, by: 'owner' });
  assert.equal(byOwner.groups.rows.find((g: any) => g.owner === 'ana').reached.booked, 1);
});

test('telecaller_scorecard: per person, the people a manager may compare', () => {
  const r = runTool('telecaller_scorecard', 'mgr', { from: D, to: D });
  const ana = r.people.rows.find((p: any) => p.user_id === h.ids.ana);
  const ben = r.people.rows.find((p: any) => p.user_id === h.ids.ben);
  assert.equal(ana.calls_made, 2);
  assert.equal(ana.connect_rate_percent, 100);
  assert.equal(ana.talk_minutes, 3);
  assert.equal(ana.site_visits_done, 1);
  assert.equal(ana.bookings, 1);
  assert.equal(ana.avg_minutes_to_first_call, 77);
  assert.equal(ben.calls_made, 1);
  assert.equal(ben.connect_rate_percent, 0);
  assert.equal(ben.leads_lost, 1);
  const own = runTool('telecaller_scorecard', 'ana', { from: D, to: D });
  assert.deepEqual(own.people.rows.map((p: any) => p.user_id), [h.ids.ana]);
});

test('speed_to_lead: bands, median, the waiting list, scope and the cap', () => {
  const r = runTool('speed_to_lead', 'admin', { from: D, to: D, project_id: project });
  assert.equal(r.totals.leads, 4);
  assert.equal(r.totals.called, 3);
  assert.equal(r.totals.median_minutes_to_first_call, 10);
  const band = (b: string) => r.bands.find((x: any) => x.band === b).leads;
  assert.equal(band('within 5 minutes'), 1);
  assert.equal(band('5 to 15 minutes'), 1);
  assert.equal(band('1 to 4 hours'), 1);
  assert.equal(band('not called yet'), 1);
  assert.deepEqual(r.waiting.rows.map((x: any) => x.lead_id), [ids.L3]);

  const ana = runTool('speed_to_lead', 'ana', { from: D, to: D });
  assert.equal(ana.totals.leads, 2, 'a telecaller sees only their own leads');
  assert.equal(ana.waiting.count, 0);

  const many = runTool('speed_to_lead', 'admin', { from: D2, to: D2 });
  assert.equal(many.waiting.count, 55);
  assert.equal(many.waiting.rows.length, 50);
  assert.equal(many.waiting.truncated, true);
  const c = common.capped([1, 2, 3], 5);
  assert.equal(c.truncated, undefined);
});

test('paid_leads_not_called: paid sources with no call and no work', () => {
  const r = runTool('paid_leads_not_called', 'admin', { from: D, to: D, hours: 2 });
  assert.equal(r.totals.not_called, 1);
  assert.equal(r.leads.rows[0].lead_id, ids.L3);
  assert.equal(r.leads.rows[0].source, 'Google Ads');
  assert.ok(r.leads.rows[0].hours_waiting >= 200);
  assert.equal(runTool('paid_leads_not_called', 'ana', { from: D, to: D }).totals.not_called, 0);
});

test('lost_reasons: by reason and source, and last call results', () => {
  const r = runTool('lost_reasons', 'admin', { from: D, to: D, project_id: project });
  assert.equal(r.totals.lost, 1);
  assert.deepEqual(r.by_reason, [{ reason: 'Budget mismatch', leads: 1 }]);
  assert.equal(r.by_source[0].source, 'Website');
  assert.deepEqual(r.last_call_results.map((x: any) => [x.disposition, x.leads]), [['Interested', 1]]);
});

test('period_compare: this period against the day before', () => {
  const r = runTool('period_compare', 'admin', { from: D, to: D, project_id: project });
  assert.deepEqual(r.previous_period, { from: D1, to: D1, days: 1 });
  assert.equal(r.totals.leads.now, 4);
  assert.equal(r.totals.leads.before, 1);
  assert.equal(r.totals.leads.change, 3);
  assert.equal(r.totals.bookings.now, 1);
  assert.equal(r.totals.spend_inr.now, 1000);
  assert.ok(r.biggest_changes.rows.length > 0);
  assert.ok(Math.abs(r.biggest_changes.rows[0].change) >= Math.abs(r.biggest_changes.rows.at(-1).change));
  assert.equal(runTool('period_compare', 'mgr', { from: D, to: D, project_id: project }).totals.spend_inr, null);
});

test('duplicates_overview: groups by reason inside the scope, no emails or numbers', () => {
  const r = runTool('duplicates_overview', 'admin');
  const email = r.groups_by_reason.find((g: any) => g.kind === 'email');
  assert.ok(email.groups >= 1);
  assert.ok(r.largest_groups.rows.some((g: any) => g.lead_ids.includes(ids.DUP1) && g.lead_ids.includes(ids.DUP2)));
  assert.ok(!JSON.stringify(r).includes('dup@analysis.test'));
  const ana = runTool('duplicates_overview', 'ana');
  assert.equal(ana.groups_by_reason.find((g: any) => g.kind === 'email').groups, 0, "Ben's duplicates are not in Ana's view");
});

test('inventory_vs_demand: flats against leads by configuration', () => {
  const r = runTool('inventory_vs_demand', 'admin', { from: D, to: D, project_id: project });
  const p = r.projects.rows[0];
  assert.equal(p.project_id, project);
  assert.deepEqual(p.flats, { total: 6, available: 5, held: 0, booked: 1, sold: 0, not_for_sale: 0 });
  assert.equal(p.leads, 4);
  assert.equal(p.bookings, 1);
  assert.equal(p.leads_per_available_flat, 0.8);
  const two = p.by_configuration.find((c: any) => c.configuration === '2 BHK');
  assert.deepEqual(two, { configuration: '2 BHK', available_flats: 3, leads: 2 });
});

test('booking values: hidden from roles that do not see bookings in the CRM, counts kept', () => {
  const daily = runTool('crm_daily_update', 'ana', { from: D, to: D });
  assert.equal(daily.totals.bookings, 1);
  assert.equal(daily.totals.booking_value_lakhs, null);
  assert.ok(daily.per_person.rows.every((p: any) => p.booking_value_lakhs === null));
  assert.ok(daily.notes.some((n: string) => /Booking values are left out/.test(n)));
  const card = runTool('telecaller_scorecard', 'ana', { from: D, to: D });
  assert.equal(card.people.rows[0].bookings, 1);
  assert.equal(card.people.rows[0].booking_value_lakhs, null);
  const stock = runTool('inventory_vs_demand', 'ana', { from: D, to: D, project_id: project });
  assert.equal(stock.projects.rows[0].booking_value_lakhs, null);
  assert.ok(stock.notes.some((n: string) => /Booking values are left out/.test(n)));
  // A booking role still sees them.
  assert.equal(runTool('telecaller_scorecard', 'mgr', { from: D, to: D }).people.rows.find((p: any) => p.user_id === h.ids.ana).booking_value_lakhs, 85);
  assert.equal(runTool('crm_daily_update', 'admin', { from: D, to: D }).totals.booking_value_lakhs, 85);
});

test('crm_daily_update: the team view needs the Reports part switched on', () => {
  const features = h.db.getSetting('features', {}) as Record<string, boolean>;
  h.db.setSetting('features', { ...features, reports: false });
  try {
    const r = runTool('crm_daily_update', 'admin', { from: D, to: D });
    assert.equal(r.scope, 'self');
    assert.deepEqual(r.per_person.rows.map((p: any) => p.user_id), [h.ids.admin]);
  } finally {
    h.db.setSetting('features', features);
  }
  assert.equal(runTool('crm_daily_update', 'admin', { from: D, to: D }).scope, 'team');
});

test('own view: the one per-person row matches the totals; calls before the enquiry do not count as a response', () => {
  const D3 = istDay(-15);
  // Ana is pre-sales on Ben's lead; a call was made to the number an hour before the enquiry came in, none after.
  const early = addLead('PS1', { owner_id: h.ids.ben, presales_id: h.ids.ana, source: 'Website', created_at: `${D3} 05:00:00` });
  phoneCall(h.ids.ana, early, `${D3} 04:00:00`);
  insert('calls', { lead_id: early, user_id: h.ids.ana, provider_id: 'analysis-early', status: 'completed', duration_seconds: 30, created_at: `${D3} 04:30:00` });
  const own = runTool('crm_daily_update', 'ana', { from: D3, to: D3 });
  assert.equal(own.totals.new_leads, 1);
  const row = own.per_person.rows[0];
  assert.equal(row.new_leads, own.totals.new_leads);
  assert.equal(row.calls_made, own.totals.calls_made);
  assert.equal(row.site_visits_done, own.totals.site_visits_done);
  assert.equal(row.bookings, own.totals.bookings);
  assert.equal(own.totals.still_not_called, 1, 'a call before the enquiry is not a response to it');
  const speed = runTool('speed_to_lead', 'admin', { from: D3, to: D3 });
  assert.equal(speed.totals.called, 0);
  assert.equal(speed.bands.find((x: any) => x.band === 'within 5 minutes').leads, 0);
});

test('spend: one rule for sources and campaigns, and spend with no leads still counts', () => {
  const D4 = istDay(-18);
  addLead('MX', { owner_id: h.ids.ben, source: 'Meta Ads', utm_campaign: 'Spring X', created_at: `${D4} 05:00:00` });
  addLead('MY', { owner_id: h.ids.ben, source: 'Meta Ads', utm_campaign: 'Spring Y', created_at: `${D4} 05:00:00` });
  insert('mkt_insights', { day: D4, campaign_id: '130001', campaign: 'Spring X', spend: 700, simulated: 0 });
  insert('ad_spend', { source: 'Meta Ads', project_id: project, spend_date: D4, amount_inr: 300, campaign: 'Spring Y' });
  // Typed for Spring X too: synced insights win for that campaign, so it is not counted twice.
  insert('ad_spend', { source: 'Meta Ads', project_id: project, spend_date: D4, amount_inr: 999, campaign: 'Spring X' });
  // A portal that was paid but brought no leads at all.
  insert('ad_spend', { source: 'Housing.com', project_id: project, spend_date: D4, amount_inr: 500, campaign: '' });
  const r = runTool('campaign_cost', 'admin', { from: D4, to: D4 });
  const meta = r.by_source.find((s: any) => s.source === 'Meta Ads');
  assert.equal(meta.spend_inr, 1000);
  assert.equal(meta.spend_from, 'mixed');
  const camp = (n: string) => r.by_campaign.rows.find((c: any) => c.campaign === n);
  assert.deepEqual([camp('Spring X').spend_inr, camp('Spring X').spend_from], [700, 'meta_insights']);
  assert.deepEqual([camp('Spring Y').spend_inr, camp('Spring Y').spend_from], [300, 'ad_spend']);
  const housing = r.by_source.find((s: any) => s.source === 'Housing.com');
  assert.equal(housing.leads, 0);
  assert.equal(housing.spend_inr, 500);
  assert.equal(housing.cost_per_lead_inr, null);
  assert.equal(r.totals.spend_inr, 1500);
  assert.equal(r.totals.cost_per_lead_inr, 750);
  assert.equal(runTool('period_compare', 'admin', { from: D4, to: D4 }).totals.spend_inr.now, 1500, 'the same spend as campaign_cost');
});
