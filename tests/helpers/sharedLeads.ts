// Shared leads in tests: the usual people, one project each, the switch, and quick ways to make and share a lead.
import assert from 'node:assert/strict';
import { startHarness, type Harness } from './harness.ts';

let seq = 0;

export interface SharedKit extends Harness {
  /** Project ids: p1 is the lead's, p2 and p3 are other people's. */
  p1: number; p2: number; p3: number;
  switchOn: (more?: Record<string, unknown>) => Promise<void>;
  switchOff: () => Promise<void>;
  /** A lead written straight to the table (one owner, no history). */
  lead: (fields?: Record<string, string | number | null>) => number;
  /** Shares a lead with these people by name; the first is the main person. */
  share: (leadId: number, who: string[]) => Promise<void>;
  shared: (who: string[], fields?: Record<string, string | number | null>) => Promise<number>;
  raw: (leadId: number) => any;
  part: (leadId: number, who: string) => any;
  notes: (who: string) => { title: string; body: string; link: string }[];
}

/**
 * People: ann, bob and cat are telecallers (projects p1, p2, p3); boss is a closing manager over ann; cm is a closing manager with
 * nobody under them; src a sourcing manager; site a site head of p2 only; wide a telecaller with "All leads"; pay does payment follow-up on p2.
 */
export async function sharedKit(dir: string): Promise<SharedKit> {
  const h = await startHarness(dir);
  const [p1, p2, p3] = h.db.all('SELECT id FROM projects ORDER BY id LIMIT 3').map((p: any) => p.id);
  await h.addUser('ann', 'telecaller', [p1]);
  await h.addUser('bob', 'telecaller', [p2]);
  await h.addUser('cat', 'telecaller', [p3]);
  await h.addUser('boss', 'closing_manager', [p1]);
  await h.addUser('cm', 'closing_manager', [p2]);
  await h.addUser('src', 'sourcing_manager');
  await h.addUser('site', 'site_head', [p2]);
  await h.addUser('wide', 'telecaller');
  await h.addUser('pay', 'payment_followup', [p2]);
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.boss, h.ids.ann);
  h.db.run(`UPDATE users SET data_scope = 'all' WHERE id = ?`, h.ids.wide);

  const settings = async (body: Record<string, unknown>) => {
    const r = await h.call('PUT', '/api/shared-leads/settings', 'admin', body);
    assert.equal(r.status, 200, JSON.stringify(r.data));
  };
  const lead = (fields: Record<string, string | number | null> = {}) => {
    seq += 1;
    const row: Record<string, string | number | null> = { name: `Customer Number${seq}`, phone: `+91981${String(seq).padStart(7, '0')}`, source: 'Website', project_id: p1, ...fields };
    const keys = Object.keys(row);
    return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
  };
  const share = async (leadId: number, who: string[]) => {
    const r = await h.call('POST', '/api/leads/share', 'admin', { lead_ids: [leadId], to: 'selected', people: who.map((w) => ({ user_id: h.ids[w] })), main_user_id: h.ids[who[0]] });
    assert.deepEqual([r.status, r.data.shared, r.data.skipped], [200, [leadId], []], JSON.stringify(r.data));
  };
  return {
    ...h, p1, p2, p3, lead, share,
    switchOn: (more = {}) => settings({ enabled: true, max_people: 5, gap_minutes: 60, daily_limit: 3, ...more }),
    switchOff: () => settings({ enabled: false, max_people: 5, gap_minutes: 60, daily_limit: 3 }),
    shared: async (who, fields = {}) => { const id = lead(fields); await share(id, who); return id; },
    raw: (leadId) => h.db.get('SELECT * FROM leads WHERE id = ?', leadId),
    part: (leadId, who) => h.db.get('SELECT * FROM lead_members WHERE lead_id = ? AND user_id = ?', leadId, h.ids[who]),
    notes: (who) => h.db.all('SELECT title, body, link FROM notifications WHERE user_id = ? ORDER BY id', h.ids[who]).map((n: any) => ({ ...n })),
  };
}
