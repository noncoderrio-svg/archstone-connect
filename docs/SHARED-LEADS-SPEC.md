# Shared leads: build specification

Status: 26 Dec 2026. For the builders CORE, CALLS, SALES, CHAT_AI, WEB and APP.
The owner's decisions are final. Where `SHARED-LEADS-BRIEF.md` says something else, this file wins.
The tables of section 2 and the SQL of section 3.2 were run against the real schema (in memory) before they were written here.
`heldSql`, the summary and everything after section 3 are design, not yet run.

Contents: 0 Rules, 1 Words, 2 Tables and settings, 3 Shared helpers, 4 What a person's view of a lead holds,
5 Lists, search and counts, 6 Every write, 7 The summary on the lead, 8 Sharing and people, 9 API,
10 Notifications, 11 Hints that go silent, 12 Queue order and silent limits, 13 Response alerts, 14 Reports and credit,
15 Other subjects, 16 Route table, 17 Jobs, webhooks and pushes, 18 AI tools, 19 Files and owners, 20 Web and app,
21 Tests, 22 Build order, 23 Known limits and choices made here.

---

## 0. Rules every builder follows

1. **Closed by default.** `leadScope`, `visibleLead` and `workableLead` stay, but for everyone except an admin they now
   leave shared leads out (list) or answer 404 (one lead). A place that nobody converted shows nothing. It never leaks.
   To let a member in, a route must use `leadView`, `viewLead` or `workLead` from section 3, on purpose.
2. **Two filters, always both.** The lead comes from `leadView` or `viewLead` (own values). Every child row (timeline,
   tasks, visits, calls, recordings, documents, approvals, bookings, messages, AI results) also passes `workSql`.
3. **Never return a person's name from a shared lead without `personSql`.**
4. **Same shape.** For anyone but an admin the JSON has the same fields on a shared lead as on any other lead. No
   `shared`, `part_id`, `people` or `closed_reason`. No new field that appears only on shared leads.
5. **Same words.** A row that belongs to someone else answers exactly like a row that does not exist: same status, same text.
6. **isManager() is not a privacy test.** Closing managers are callers here. Only `workPeople` decides.
7. **Leads with one owner do not change.** Every changed function takes new optional arguments only. With no row in
   `lead_members` for the lead, it runs the same statements as today.
8. Screen text: short plain English, no em dashes. Callers read only "This lead is closed." or "Do not contact" when their part stops.
9. Keep each file's line endings (`server/db.ts`, `server/services/core.ts`, `shared/domain.ts` are CRLF, `server/routes/crm.ts` is LF). No BOM.
10. Nothing about names read aloud changes. Do not touch the fixed sentences in `shared/spokenAlerts.ts`.

---

## 1. Words

- **Shared lead**: a lead with at least one row in `lead_members`. Once shared it stays shared, for ever, even with one person left. That is what keeps old work private.
- **Part**: one person's row in `lead_members`. Their project, stage, heat, tags, notes and so on.
- **On the lead**: the part is `active` or `closed`. A `removed` part gives no access.
- **Open part**: `status = 'active'` and stage not `Lost` or `Unqualified`.
- **Main person**: `leads.owner_id`. Owns the WhatsApp chat. Always a person on the lead.
- **Caller**: anyone who sees only their own work. This includes a closing manager with nobody under them.

---

## 2. Tables and settings (CORE: `server/db.ts`)

Additive tables only. No new column on any existing table. No backfill. Add at the end, after the MCP tables.

```sql
CREATE TABLE IF NOT EXISTS lead_members (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  user_id INTEGER NOT NULL REFERENCES users(id),
  project_id INTEGER REFERENCES projects(id),
  status TEXT NOT NULL DEFAULT 'active',          -- active | closed | removed
  closed_reason TEXT NOT NULL DEFAULT '',         -- do_not_contact | wrong_number | booked | stopped | handed_over | admin
  closed_at TEXT,
  closed_by INTEGER,
  added_via TEXT NOT NULL DEFAULT 'admin',        -- owner | admin | rule | handoff | handover | merge
  added_by INTEGER,
  added_at TEXT NOT NULL DEFAULT (datetime('now')),
  stage TEXT NOT NULL DEFAULT 'Not Contacted',
  lost_reason TEXT NOT NULL DEFAULT '',
  do_not_contact INTEGER NOT NULL DEFAULT 0,      -- this person's own mark
  labels TEXT NOT NULL DEFAULT '[]',
  notes TEXT NOT NULL DEFAULT '',
  last_disposition TEXT NOT NULL DEFAULT '',
  first_response_at TEXT,
  last_activity_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now')),
  email TEXT NOT NULL DEFAULT '',
  configuration TEXT NOT NULL DEFAULT '',
  budget_lakhs REAL,
  preferred_location TEXT NOT NULL DEFAULT '',
  timeline TEXT NOT NULL DEFAULT '',
  profile TEXT NOT NULL DEFAULT '{}',
  kyc_pan_enc TEXT NOT NULL DEFAULT '',
  kyc_aadhaar_last4 TEXT NOT NULL DEFAULT '',
  kyc_aadhaar_hash TEXT NOT NULL DEFAULT '',
  score INTEGER NOT NULL DEFAULT 0,
  temperature TEXT NOT NULL DEFAULT 'Cold',
  score_reason TEXT NOT NULL DEFAULT '',
  score_factors TEXT,
  temperature_set_by INTEGER,
  temperature_set_at TEXT,
  temperature_note TEXT NOT NULL DEFAULT '',
  hot_at TEXT,
  sla_warned INTEGER NOT NULL DEFAULT 0,
  sla_alerted INTEGER NOT NULL DEFAULT 0,
  sla_escalated INTEGER NOT NULL DEFAULT 0,
  inactive_alerted INTEGER NOT NULL DEFAULT 0,
  UNIQUE (lead_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_lead_members_user ON lead_members(user_id, status, lead_id);

-- Whose work a row is, when its own person column does not say so (a manager acting on someone's part, a system
-- row, an automatic message). Written for shared leads only.
CREATE TABLE IF NOT EXISTS lead_work_owner (
  kind TEXT NOT NULL,      -- activity | visit | approval | booking | score_event | suggestion | message | lead_phone
  ref_id INTEGER NOT NULL,
  user_id INTEGER NOT NULL REFERENCES users(id),
  lead_id INTEGER NOT NULL,
  PRIMARY KEY (kind, ref_id, user_id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS idx_lead_work_owner_lead ON lead_work_owner(lead_id);

-- The project of each person on a "send to several people" routing rule, and who is the main person.
CREATE TABLE IF NOT EXISTS lead_route_people (
  route_id INTEGER NOT NULL REFERENCES lead_routes(id) ON DELETE CASCADE,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  project_id INTEGER REFERENCES projects(id),
  is_main INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (route_id, user_id)
) WITHOUT ROWID;
```

`lead_routes.mode` is free text already. It gains two values: `selected` (everyone on the rule) and `on_duty` (all telecallers on duty). Old rows keep `round_robin` and `workload`.

Every kind has one owner row at most, except `lead_phone`, which may have several.

Kinds added with the hand-off chain (section 8.5), all written by `sharedLeads.ts`. About a part (`ref_id` is the part's id): `handed_to` (who the lead was handed to), `part_from` (who it came from), `presales` (who reads as its pre-sales), `handed_apart` (the person it was handed to had a part of their own, so the two are no chain). About a timeline line: `activity_seen` and `activity_kept` (several people each). About a visit: `visit_from` (several). About a file: `document`. About a flat on hold: `unit`. About a booking: `booking` is whose lead it is on now, `booking_credit` who the sale counts for once the booking has moved on.

**Setting** `shared_leads` in `settings`, read with `sharedRules()`:

```json
{ "enabled": false, "max_people": 5, "gap_minutes": 60, "daily_limit": 3 }
```

- It is **not** added to `FEATURES` in `shared/domain.ts`. That map goes to every signed-in person in `/api/auth/me`, so a caller could read it. The Settings page shows it to admins as one more switch.
- Off: nothing new can be shared (hand, bulk, rule, adding a person). Rules with the new modes fall back to one person (section 8.6). Everything else keeps working for leads already shared: privacy, removing, closing, reopening, stop everyone, limits.
- `max_people` 2 to 20, counts active parts. `gap_minutes` 0 to 1440, `daily_limit` 0 to 20 (0 means no limit).

`shared/domain.ts` (CORE) adds:

```ts
/** Who an admin may put on a shared lead. */
export const SHARED_LEAD_ROLES: readonly Role[] = ['telecaller', 'closing_manager'];
/** Lowest to highest, for the one stage an admin sees on a shared lead. A custom stage ranks with Contacted. */
export const SHARED_STAGE_ORDER = ['Not Contacted', 'Did Not Respond', 'Contacted', 'Future Prospect', 'Qualified',
  'Site Visit Scheduled', 'Site Visit Done', 'Working Deal'] as const;
export const SHARED_DEFAULTS = { enabled: false, max_people: 5, gap_minutes: 60, daily_limit: 3 };
/** Admin screens only. */
export const PART_CLOSED_LABELS: Record<string, string> = {
  do_not_contact: 'Marked do not contact', wrong_number: 'Wrong number', booked: 'Closed by a booking',
  stopped: 'Stopped by an admin', handed_over: 'Handed over', admin: 'Closed by an admin',
};
```

---

## 3. Shared helpers (CORE: new file `server/services/sharedLeads.ts`)

### 3.1 Signatures

```ts
export type Viewer = Pick<SessionUser, 'id' | 'role' | 'data_scope' | 'project_ids'>;

// ---------- Rules ----------
export interface SharedRules { enabled: boolean; max_people: number; gap_minutes: number; daily_limit: number }
export function sharedRules(): SharedRules;
/** 404 "This feature is switched off by the administrator." when off. Called after the admin check. */
export function assertSharingOn(): void;

// ---------- Is it shared, and who is on it ----------
export interface Member { id: number; lead_id: number; user_id: number; project_id: number | null; status: 'active' | 'closed' | 'removed'; /* ...every column */ }
export function anyShared(): boolean;                       // SELECT 1 FROM lead_members LIMIT 1
export function isShared(leadId: number): boolean;
export const sharedSql = (leadExpr: string) => `EXISTS (SELECT 1 FROM lead_members sm WHERE sm.lead_id = ${leadExpr})`;
export function memberOf(leadId: number, userId: number | null | undefined): Member | undefined;   // any status
export function membersOf(leadId: number, only?: 'on_lead' | 'active' | 'open'): Member[];         // by id; default: all rows

// ---------- Whose work may this viewer see ----------
/** 'all' for an admin. Otherwise the people, and (site heads) the projects, whose work is visible. */
export type WorkPeople = 'all' | { users: number[]; projects: number[] };
export function workPeople(viewer: Viewer): WorkPeople;
/** SQL condition, no parameters: true on a lead that is not shared, or when `personExpr` is someone the viewer may see. */
export function workOn(viewer: Viewer, leadExpr: string, personExpr: string): string;
export type WorkTable = 'activities' | 'tasks' | 'site_visits' | 'calls' | 'phone_calls' | 'call_recordings' | 'call_ai'
  | 'documents' | 'approvals' | 'bookings' | 'units' | 'lead_phones' | 'score_events' | 'lead_suggestions' | 'wa_messages';
/** The same for a whole table under an alias: workSql(user, 'tasks', 't'). Always in brackets, always safe to AND. */
export function workSql(viewer: Viewer, table: WorkTable, alias: string): string;
/** One row. False on a shared lead when it is not theirs to see. */
export function canSeeWork(viewer: Viewer, table: WorkTable, id: number): boolean;
/** SQL for a person's name: the name when visible, 'Office' otherwise, NULL when there is nobody. */
export function personSql(viewer: Viewer, userAlias: string, leadExpr: string): string;

// ---------- The viewer's own view of leads ----------
/** Use instead of leadScope(): `FROM ${v.from} l ... WHERE ${v.sql}`. Scope is already inside `from`. params is always []. */
export function leadView(viewer: Viewer): { from: string; sql: 'l.deleted_at IS NULL'; params: number[] };
/** One lead with the viewer's own values. 404 "Lead not found." */
export function viewLead(viewer: SessionUser, leadId: number): any;
/** viewLead plus the view-only role check of workableLead (403). */
export function workLead(viewer: SessionUser, leadId: number): any;
/** For jobs, never for a request: the lead as one person has it (same fields as viewLead). A single-owner lead comes back as stored. */
export function partLead(leadId: number, userId: number): any | undefined;

// ---------- Writing to a part ----------
/** Whose part a change goes to (section 6.1). Null on a lead that is not shared. */
export function partFor(actor: SessionUser, lead: any, personId?: number | null): Member | null;
export type PartFields = Partial<Omit<Member, 'id' | 'lead_id' | 'user_id'>>;
/** Writes to one part, sets its updated_at, then syncSharedLead. Never call UPDATE lead_members elsewhere. */
export function updatePart(leadId: number, userId: number, fields: PartFields): void;
/** last_activity_at and updated_at now, inactive_alerted = 0, on one part or on every active part. */
export function touchPart(leadId: number, who: number | 'everyone'): void;
export function tagWork(kind: string, refId: number, userId: number, leadId: number): void;       // INSERT OR IGNORE
export function workOwnerOf(kind: string, refId: number): number | null;
/** The hand-off chain a part is in (section 8.5): who handed the lead over and still reads it as its pre-sales, and who has it now. */
export function chainOf(leadId: number, userId: number | null | undefined): { giver?: Member; holder?: Member };
/** Who has the lead this person handed over, when the two are one chain. */
export const holderFor: (leadId: number, giverUserId: number) => Member | undefined;
/** The same link as SQL, for lead_members aliases `g` (gave it) and `h` (has it). */
export const chainLinkSql: (g: string, h: string) => string;

// ---------- People (each checks nothing about the caller's role; the route does) ----------
export function shareLeads(actor: Actor, input: ShareInput): ShareResult;                          // section 8
export function addPeople(actor: Actor, leadId: number, people: PersonInput[]): Member[];
export function changePerson(actor: Actor, leadId: number, userId: number, change: PersonChange): Member;
export function removePerson(actor: Actor, leadId: number, userId: number, newMain?: number | null): void;
export function movePart(actor: Actor, leadId: number, fromUserId: number, toUserId: number, via: 'admin' | 'handoff' | 'handover', note?: string): void;
export function closePart(leadId: number, userId: number, reason: ClosedReason, byUserId: number | null): void;
export function reopenPart(leadId: number, userId: number, byUserId: number): void;
export function stopEveryone(actor: Actor, leadId: number, on: boolean, reason?: string): void;
/** After an approved or direct booking (SALES calls it inside the booking's transaction). */
export function bookPart(leadId: number, bookingId: number, creditUserId: number, byUserId: number): void;
/** After a booking is cancelled or erased. */
export function unbookPart(leadId: number, bookingId: number, byUserId: number, stage: string): void;
export function shareNewLead(leadId: number, plan: { people: PersonInput[]; mainUserId: number; via: 'rule' }, actorId: number | null): void;
export function mergeSharedLeads(keepId: number, mergeId: number): void;                           // section 15.1
export function eraseSharedLead(leadId: number): void;

// ---------- Summary, credit, limits ----------
export function syncSharedLead(leadId: number): void;                                              // section 7
/** One row per lead and person, shared or not: lead_id, user_id, project_id, stage, temperature, given_at, first_response_at, last_activity_at, source, call_list_id, status. */
export const LEAD_PEOPLE_SQL: string;
/** Who a booking counts for (sales credit): owner row `booking_credit`, else `booking`. Needs bookings `b` and leads `l` (raw). */
export const BOOKING_PERSON_SQL: string;
/** Who has the booked lead now (owner row `booking`): the buyer's contact, and who hears about its payments. Same aliases. */
export const BOOKING_HOLDER_SQL: string;
/** The columns a part and the other end of its hand-off chain always have in common: `setPart` writes them to both (section 8.5). */
export const CHAIN_COLUMNS: readonly string[];
/** 'Assigned by mapping: ', the start of the line of a lead that a routing rule gave out (section 8.6). */
export const RULE_LINE: string;
/** Leaves out follow-ups of a closed or removed part, but not of a part that was handed over (section 8.5). Needs a tasks alias. */
export const liveTaskSql: (alias: string) => string;
/** When this person may be offered or reminded about the customer again, or null when now is fine. Server use only. */
export function heldUntil(leadId: number, userId: number): string | null;
/** 1 when the lead should wait at the end of this person's queue. Needs a leadView `l`. */
export function heldSql(userId: number): string;
export function safetyOf(leadId: number): SharedSafety;                                            // admin page, section 9
export function peopleCards(viewer: SessionUser, leadId: number): PersonCard[];                    // section 9
/** Bell and phone alert to every active admin, kind 'team', link /leads/<id>?people=1. */
export function tellAdmins(leadId: number, title: string, body: string): void;
```

### 3.2 Reference code (tested; keep the meaning exact)

```ts
export function workPeople(v: Viewer): WorkPeople {
  if (v.role === 'admin') return 'all';
  const narrow = v.data_scope === 'own' || v.data_scope === 'bookings' || v.role === 'payment_followup';
  const users = narrow ? [v.id] : [v.id, ...teamOf(v.id)];
  // Only a site head sees work by project. "All leads" or "Assigned projects" given to anyone else does not open shared work.
  const projects = v.role === 'site_head' && (!v.data_scope || v.data_scope === 'projects') ? v.project_ids : [];
  return { users, projects };
}

export function workOn(v: Viewer, lead: string, person: string) {
  const p = workPeople(v);
  if (p === 'all') return '1 = 1';
  const byProject = p.projects.length
    ? ` OR EXISTS (SELECT 1 FROM lead_members vm WHERE vm.lead_id = ${lead} AND vm.user_id = ${person} AND vm.project_id IN (${ints(p.projects)}))` : '';
  return `(NOT ${sharedSql(lead)} OR ${person} IN (${ints(p.users)})${byProject})`;
}
```

`ints()` throws unless every value is an integer, and returns `NULL` for an empty list. Ids are written into the SQL, so no parameters move.

**The person behind each row** (`workSql`): the `lead_work_owner` row for that kind when there is one, else:

| Table | Person | Extra |
|---|---|---|
| activities (`activity`) | `actor_id` | also visible to everyone on the lead: `type IN ('created','enquiry')`, or the rule's line (`type = 'assign'` and the title starts with `RULE_LINE`), when the person behind the row is nobody or an admin. Every other row with no actor and no owner row is for admins only. Payment Follow-up (scope `bookings`) also reads the lines of type `payment`, `approval` and `stage` whose person is the `booking` or `booking_credit` person of an active booking on one of their projects, and nothing else of that person |
| tasks | `owner_id` | |
| site_visits (`visit`) | `COALESCE(created_by, host_id)` | |
| calls, phone_calls, call_recordings | `user_id` | |
| call_ai | the recording's `user_id` | suggestions follow their call_ai row |
| documents (`document`) | `uploaded_by` | the owner row is written when someone uploads for another person (6.2), and when the lead moves (8.5) |
| approvals (`approval`) | `requested_by` | |
| bookings (`booking`) | the approval's `requested_by` | an owner row is always written for a booking on a shared lead. It names whoever has the lead now: it moves with a booked lead that is passed on or given back (8.5) |
| units | `held_by` | |
| lead_phones (`lead_phone`) | any owner row, or `created_by` | `created_by IS NULL` is visible to all |
| score_events (`score_event`) | `actor_id` | |
| lead_suggestions (`suggestion`) | owner row only | |
| wa_messages (`message`) | see below | |

`wa_messages` on a shared lead is visible to a non-admin only when all are true: the lead's `owner_id` is in `workPeople().users`; the message has no owner row, or its owner is in `users`; the message's number has no `user_id` in `wa_numbers`, or that person is in `users`.

The remaining fragments (also tested). `U` is `ints(users)`; for an admin each is `1 = 1` or the plain name:

```sql
-- workSql(v, 'wa_messages', 'm')
(NOT <sharedSql m.lead_id> OR ((SELECT wl.owner_id FROM leads wl WHERE wl.id = m.lead_id) IN (U)
  AND NOT EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'message' AND wo.ref_id = m.id AND wo.user_id NOT IN (U))
  AND NOT EXISTS (SELECT 1 FROM wa_numbers wn WHERE wn.id = m.number_id AND wn.user_id IS NOT NULL AND wn.user_id NOT IN (U))))
-- workSql(v, 'lead_phones', 'p')
(NOT <sharedSql p.lead_id> OR p.created_by IS NULL OR p.created_by IN (U)
  OR EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'lead_phone' AND wo.ref_id = p.id AND wo.user_id IN (U)))
-- personSql(v, 'u', 'a.lead_id')
CASE WHEN u.id IS NULL THEN NULL WHEN <workOn(v, 'a.lead_id', 'u.id')> THEN u.name ELSE 'Office' END
-- liveTaskSql('t')
NOT EXISTS (SELECT 1 FROM lead_members lt WHERE lt.lead_id = t.lead_id AND lt.user_id = t.owner_id AND lt.status != 'active'
  AND NOT (lt.status = 'closed' AND lt.closed_reason = 'handed_over' AND lt.do_not_contact = 0))
-- LEAD_PEOPLE_SQL, used as FROM ${LEAD_PEOPLE_SQL} lp
(SELECT l.id AS lead_id, l.owner_id AS user_id, l.project_id, l.stage, l.temperature, l.created_at AS given_at, l.first_response_at,
   l.last_activity_at, l.source, l.call_list_id, 'active' AS status
 FROM leads l WHERE l.deleted_at IS NULL AND l.owner_id IS NOT NULL AND NOT <sharedSql l.id>
 UNION ALL SELECT m.lead_id, m.user_id, m.project_id, m.stage, m.temperature, m.added_at, m.first_response_at,
   m.last_activity_at, l.source, l.call_list_id, m.status
 FROM lead_members m JOIN leads l ON l.id = m.lead_id WHERE l.deleted_at IS NULL AND m.status != 'removed')
```

An owner row replaces the person column, it does not add to it: `COALESCE((SELECT wo.user_id FROM lead_work_owner wo WHERE wo.kind = 'activity' AND wo.ref_id = a.id LIMIT 1), a.actor_id)`.

**`leadView`** for an admin: `(SELECT l0.*, EXISTS(...) AS shared, NULL AS part_id, NULL AS part_status, l0.created_at AS given_at FROM leads l0)`.
For anyone else it is two halves joined with `UNION ALL`, each listing every column of `leads` by name (read once from `PRAGMA table_info(leads)`):

1. `FROM leads l WHERE <today's scope with its numbers written in> AND NOT EXISTS (member row)`; every column as stored; `0 AS shared, NULL AS part_id, NULL AS part_status, l.created_at AS given_at`.
2. `FROM lead_members m JOIN leads l ON l.id = m.lead_id WHERE l.deleted_at IS NULL AND m.status != 'removed' AND <m is visible> AND m.id = (<the best visible part>)`; columns by section 4; `1, m.id, m.status, m.added_at`.

"Visible" is `user_id IN (users) OR project_id IN (projects)`. For the `bookings` scope (Payment Follow-up) it is instead: the part has stage `Booked` and the lead has a booking on one of the viewer's projects.
"Best visible part": `ORDER BY user_id = <viewer> DESC, status = 'active' DESC, last_activity_at DESC, id LIMIT 1`. So a caller always gets their own part, and a manager gets their own, or the part of someone under them that moved last.

When `anyShared()` is false, both `leadScope` and `leadView` give today's result with nothing added.

Do not alias a table as `sm`, `vm`, `wo`, `wr`, `wl`, `wn`, `lt` or `ap` around these fragments. In a query that groups or joins, use `v.from` wherever it says `leads l` today (`JOIN ${v.from} l`, `LEFT JOIN ${v.from} l`).

Speed, measured on a cut-down leads table with 60,000 rows and 3,000 shared leads: a caller's list 2 ms, a 13-person team 26 ms, 40 people 70 ms. Admin queries keep their indexes.

### 3.3 Changes in `server/services/core.ts` (CORE)

- Rename today's body to `export function rawLeadScope(user)`. `leadScope(user)` returns `rawLeadScope` and, for a non-admin when `anyShared()`, adds ` AND NOT EXISTS (SELECT 1 FROM lead_members sm WHERE sm.lead_id = l.id)`. (`tests/hierarchy.test.ts` checks the exact text with no shared lead, so the addition must depend on `anyShared()`.)
- `visibleLead` and `workableLead` follow from `leadScope`. No other change.
- `presentLead` also removes `part_id`, `part_status` and `given_at` for everyone, and `shared` unless the user is an admin.

### 3.4 Changed shared functions (all new arguments optional)

| Function | File, builder | New form | On a shared lead |
|---|---|---|---|
| `logActivity` | leads.ts, CORE | `(leadId, type, title, body, actorId, opts?: { for?: number \| 'everyone' })`, returns the new id | Inserts the row. `for` given: writes the owner row (when it differs from the actor) and touches that part. Not given and the actor is on the lead: touches the actor's part. `'everyone'`: touches every active part, no owner row. Otherwise touches no part. `leads.last_activity_at` follows from `syncSharedLead`; an admin's own row also sets it directly |
| `markResponded` | leads.ts, CORE | `(leadId, userId?)` | Sets that part's `first_response_at` when empty. With no user, or a user who is not on the lead: only the lead row |
| `changeStage` | leads.ts, CORE | `(lead, stage, actorId, lostReason, opts: { via?, for? })` | Writes to the part of `opts.for`, else `lead.part_id`'s person, else the actor's part, else throws 400 "Choose whose part to change." Never writes `leads.stage`. Never moves a part out of `Booked` because of a visit |
| `assignLead` | leads.ts, CORE | unchanged | Throws an Error. Every caller of it is listed in this file and must handle shared leads first |
| `ingestLead` | leads.ts, CORE | unchanged | Section 8.6 and 15.3 |
| `protectionOf` | protection.ts, CORE | unchanged | The follow-up check looks only at tasks of `lead.owner_id` (which is the viewed person in a view) |
| `leadFilters` | filters.ts, CORE | `(q, options: { skipStage?, nameOnly?, viewer? })` | Section 5 |
| `rescore` | scoring.ts, SALES | `opts.userId?` | Works out that part, or every active part when not given, then `syncSharedLead` |
| `factorsFor` | scoring.ts, SALES | `(leadId, rules, userId?)` | Uses `partLead` and only that person's visits and calls. WhatsApp replies count for the main person only |
| `setTemperature`, `suggestTemperature` | scoring.ts, SALES | last argument `userId?` | Writes to the part; the event and the suggestion get an owner row |
| `runWorkflows` | workflows.ts, SALES | `(trigger, leadId, occasion, userId?)` | Section 15.5 |
| `livePeople` | leadPresence.ts, CALLS | `(ids, viewerId, viewer?)` | Without `viewer`, shared leads are left out |
| `draftReply`, `summarize`, `askAssistant` | ai.ts, CHAT_AI | last argument `viewer?` | Without it, no messages and no activity are put in the prompt |

---

## 4. What a person's view of a lead holds

Every column of `leads`, on a shared lead, for anyone but an admin. A column added to `leads` later is `NULL` here until someone sorts it into this list. A test checks that every column is sorted.

- **From the part:** stage, lost_reason, project_id, temperature, temperature_set_by, temperature_set_at, temperature_note, score, score_reason, score_factors, hot_at, labels, notes, last_disposition, first_response_at, last_activity_at, updated_at, email, configuration, budget_lakhs, preferred_location, timeline, profile, kyc_pan_enc, kyc_aadhaar_last4, kyc_aadhaar_hash, sla_warned, sla_alerted, sla_escalated, inactive_alerted.
- **Worked out:** `owner_id` = the part's person (so "Assigned to" is the caller, and old code that gives work to the owner gives it to them). `presales_id` = NULL. `do_not_contact` = 1 when the lead is stopped, or the person marked it, or their part is closed. `wa_opt_in_source` = "Confirmed" when it starts with "Confirmed by " (it holds a colleague's name).
- **Chat, only when the main person is in the viewer's `users`:** unread_count (0), last_message_at, last_inbound_at, wa_number_id (NULL), sentiment, intent, language, bot_state (''), bot_tries, drip_count (0). The value in brackets is what everyone else gets.
- **Same for everyone:** id, name, phone, source, utm_source, utm_campaign, adset, ad, form_name, wa_opt_in, wa_opt_in_at, wa_opted_out_at, created_at, deleted_at, merged_into, call_list_id, enquired_at, partner_id.

An admin gets the stored lead row, which on a shared lead is the summary (section 7).

---

## 5. Lists, search and counts

`GET /leads`, both exports, search, the queue, the hot board and every count switch from `leadScope` to `leadView`. Then stage tabs, result tabs, heat, tags, project, owner and sorting all work on the caller's own values with no other change.

Inside `leadFilters` and list columns, the subqueries on child tables need the viewer:

- `OPEN_TASK` (task, overdue, action filters) adds `workSql(viewer, 'tasks', 't')` and `liveTaskSql('t')`. With no `viewer` option it adds `NOT EXISTS (member row)` instead, so an unconverted caller cannot probe.
- `CAMPAIGN_ONLY_SQL` checks for a visit: becomes a function `campaignOnlySql(viewer?)` with the same rule. Keep the constant for callers that work on raw rows.
- `owner` filter: `l.owner_id = ?`. For an admin also `OR EXISTS (SELECT 1 FROM lead_members om WHERE om.lead_id = l.id AND om.user_id = ? AND om.status != 'removed')`. For anyone else the extra part is added only when the chosen person is in `workPeople().users`. Otherwise `/leads?owner=<colleague>` would answer the question "are they on this lead?".
- `flag=shared` (new): shared leads, admins only. For everyone else it is ignored, the same as any unknown flag.
- `last_comment` and `last_actor` add `workSql(user, 'activities', 'a')`; `last_actor` uses `personSql`. `next_task_at` adds `workSql(user, 'tasks', 't')` and `liveTaskSql('t')`.
- Search by phone or email uses the view: the phone is the customer's, the email is the caller's own copy.

Admin rows on `GET /leads` gain `shared: 0 | 1` and, when shared, `people: [{ "id": 7, "name": "Asha", "stage": "Qualified", "status": "active" }]`. One query for the page, not one per row.

---

## 6. Every write

### 6.1 Whose part: `partFor(actor, lead, personId)`

1. Lead not shared: null. Do what today's code does.
2. The actor is not an admin and has nobody under them: `personId` is ignored without a word. Their own part.
3. The actor has people under them, or is a site head: `personId` when that person's part is visible to them; else their own part; else the part the view picked (`lead.part_id`). An invisible `personId` is ignored, not refused.
4. Admin: `personId` must be on the lead, else 400 "That person is not on this lead." Missing: 400 "This lead is shared. Choose whose part to change."

All write bodies below accept an optional `person_id`. It is ignored on leads that are not shared.
A write by someone other than the part's person is logged with `logActivity(..., actor.id, { for: part.user_id })`. The caller then sees it in their own timeline with the name "Office".

### 6.2 The writes

| Action | Today writes | On a shared lead |
|---|---|---|
| Stage `POST /leads/:id/stage` | leads.stage, lost_reason | The part, through `changeStage`. The Booked check looks at the part. Lost changes only this part |
| Heat `POST /leads/:id/temperature` | leads.temperature... | `setTemperature(..., part.user_id)`. `assertMayDecideTemperature` runs on the view, where the owner is the caller, so it works unchanged |
| Tags `POST /leads/:id/labels`, `PATCH labels` | leads.labels | Part labels |
| Notes `PATCH notes`, `POST /leads/:id/note` | leads.notes, activity | Part notes; the activity is the actor's |
| Edit `PATCH /leads/:id` by a caller | leads.* | `name` and `phone` go to the lead (the customer's identity is shared by all). `email`, `project_id`, `configuration`, `budget_lakhs`, `preferred_location`, `timeline`, `notes`, `labels`, `profile` go to the part. When the caller is the main person, the requirement fields are copied to the lead row too, for the admin's list |
| Edit by an admin | | `name`, `phone`, `email` and requirement fields go to the lead and to every part (a correction by the office). `project_id` without `person_id` changes only the lead's own project. `labels`, `notes`, `profile` need `person_id` |
| Call result `POST /leads/:id/call` | activity, last_disposition, first response, stage, do_not_contact | All on the actor's part. Someone not on the lead (admin, manager): the call is logged as theirs and no part changes. Closed part: refused as today for do not contact, except when the caller has a call of their own waiting for its result (`calls.pending = 1`); then it is saved with no stage change |
| Wrong Number | leads.do_not_contact = 1 | Stage `Unqualified` if it was Not Contacted, own mark set, `closePart(..., 'wrong_number')`, admins told |
| Follow-up `POST /leads/:id/tasks` | tasks | `owner_id` = the part's person. Closed part: 422 "This contact is marked do not contact." |
| Finish or move a follow-up `/tasks/:id/*` | tasks | Only when `canSeeWork(user, 'tasks', id)`. Else the same 404 as an unknown id |
| Visit `POST /visits` | site_visits, task, stage | `host_id` and the task go to the part's person. When someone else books it for them, add an owner row `visit` |
| Visit confirm, reschedule, check-in, complete | | `visitFor` adds `canSeeWork(user, 'site_visits', id)` with the same 404. Stage, task, revisit and messages use `partLead(v.lead_id, <the visit's person>)`, not the raw lead |
| Booking request `POST /approvals`, `POST /units/:id/book` | approvals, bookings | `requested_by` = the actor. Someone not on the lead asks for a person: owner row `approval` for that part. Closed part: 422 as above |
| Hold a flat | units | Unchanged (`held_by` is the actor) |
| Documents `POST /leads/:id/documents` | documents | `uploaded_by` = the actor. The file is the uploader's own when they have a part. Someone with no part who reads exactly one deal (one part, or the two ends of one hand-off chain: the owner's manager, a site head) uploads it for that person: owner row `document` and the line `{ for: person }`, as for a note or a call (8.5). `?person_id=` names the person (an admin, or someone who sees several people at work); one they cannot see is ignored without a word. With several parts in sight and nobody named, or for an admin who names nobody, the file stays the uploader's own |
| KYC numbers | leads.kyc_* | Part columns. Copied to the lead row when the lead row is empty. They are in `CHAIN_COLUMNS`: saved on either end of a hand-off chain they are on both, and `movePart` copies them to whoever gets the lead and back (8.4). A person added to the lead starts without them (`customerFacts` leaves them out) |
| Other numbers `POST /leads/:id/phones` | lead_phones | When a colleague already added that number: add an owner row for this caller and answer 201 as for a new one. Delete removes only the caller's claim; the row goes when nobody claims it |
| Do not contact `PATCH do_not_contact` | leads.do_not_contact | 6.3 |
| Hand off `POST /leads/:id/handoff` | owner | 8.4 |
| Assign `POST /leads/assign` | owner | 8.5 |
| Manager note | activity | Unchanged row, no part touched. Visible by `workSql` as well as by `isManager` |
| Google contact | activity | Unchanged |

### 6.3 Do not contact and wrong number

- **A caller marks it:** own mark = 1 and `closePart(lead, caller, 'do_not_contact', caller)`. `leads.do_not_contact` is not touched. Nobody else is stopped or told. Admins are told (section 10) and see it on that person's card.
- **The same caller removes their own mark:** allowed, as on any other lead. The part opens again and admins are told.
- **A caller tries to remove a stop that is not theirs** (admin stop, booking, closed by admin): 403 "This lead is closed. Ask an admin."
- **A manager** does this for the part of someone under them, by the same rules.
- **An admin with `person_id`:** closes or opens that part only.
- **An admin without `person_id`** (also the button in today's app 3.1): this is **Stop everyone**. `leads.do_not_contact = 1`, every active part closes with reason `stopped`. Undo sets it to 0 and opens the parts whose reason is `stopped`, and no others. Only an admin can do either.
- WhatsApp STOP from the customer keeps today's effect: `wa_opted_out_at` on the lead, for every message.
- Single-owner leads: nothing changes, including who may remove the mark.

### 6.4 What closing a part does

`closePart` sets status, reason, time and person; `do_not_contact = 1` for the first two reasons. The part keeps its stage, notes and history, and the caller still sees the lead with "Do not contact" showing. Follow-ups of a closed part stay in the table but `liveTaskSql` keeps them out of lists, reminders, overdue alerts, summaries and performance (not those of a part that was handed over: section 8.5). Then `syncSharedLead`.

If the closed part is the main person's, `owner_id` stays until an admin changes it, except after a booking (section 7). The admin alert then says so.

---

## 7. The summary on the lead (`syncSharedLead`)

The lead row is what an admin's lists, reports and Meta feedback read. It is worked out again after every part change. Parts used: not `removed`.

| Column | Value |
|---|---|
| stage | `Booked` when the lead has an active booking. Else the furthest stage among open parts, by `SHARED_STAGE_ORDER`. No open part: the furthest among closed parts that are not Lost or Unqualified. None of those: `Lost` when every part is Lost, else `Unqualified` |
| lost_reason | When the stage is Lost: the main person's reason, else the latest one. Otherwise '' |
| temperature, temperature_set_*, temperature_note, hot_at, score, score_reason, score_factors | All from one part: the hottest open part, then the highest score. No open part: the same rule among all parts |
| last_disposition | From the part with the newest activity that has a result |
| labels | Every tag used by any part, once each |
| notes, email, configuration, budget_lakhs, preferred_location, timeline, profile | Not worked out here. Written by the main person's edits and by admins (6.2) |
| first_response_at | The earliest |
| last_activity_at | The latest of the parts and the current value |
| project_id | Never changed by the summary. It is the project the customer asked about |
| do_not_contact | Never changed by the summary. Only Stop everyone sets it |
| sla_warned, sla_alerted, sla_escalated, inactive_alerted | 1, so a job that reads raw leads never alerts |

**Booking** (`bookPart`): the credited person's part becomes `Booked` and active; every other active part closes with reason `booked`; their pending approvals on this lead become `rejected` with the note "This lead is closed."; the credited person becomes the main person (`owner_id`); an owner row `booking` is written; admins are told. **Cancelled or erased booking** (`unbookPart`): the part of whoever has the booked lead now (the `booking` row; else whoever still reads Booked) goes to the given stage, and the other end of its chain with it; the others stay closed; admins are told they can open them again.

**A booked lead that moves inside its chain** (`carryWork`, `returnWork`, section 8.5): passed on by the holder, taken by a manager or given back, the `booking` row goes to whoever has the lead now, a cancelled booking too. So its payments, handover and cancellation lines (`forBooker`), the buyer's contact and the payment reminders (`BOOKING_HOLDER_SQL`) are that person's, and the pre-sales of the lead is not "sold elsewhere" (`do_not_contact` in the view stays 0, the booking stays on their page). The sale still counts for who was credited when it was approved: the first move writes that person into a `booking_credit` row, and `BOOKING_PERSON_SQL` reads it first (section 14). A booking of the giver's own that is handed over stays the giver's (both ends read it); it moves only when the giver leaves the lead.

---

## 8. Sharing and people

### 8.1 Who

- Active users in `SHARED_LEAD_ROLES`. Exception: the lead's current owner may stay on whatever their role is.
- "All on duty" means active telecallers, on duty now when the duty feature is on (`dutyStateOf(id) === 'on'`), else all active telecallers. Longest wait first (`last_assigned_at`), cut to `max_people`. Nobody on duty: 409 "No caller is on duty now."
- A booked, deleted, merged, stopped or do-not-contact lead cannot be shared. In a bulk share it comes back in `skipped` with the reason.

### 8.2 Project of each person

Given by the admin, else: the lead's project if the person is assigned to it, else their assigned project with the lowest id, else the lead's project, else none.

### 8.3 First share of a lead: what is copied

1. The current owner gets a part made from the lead row as it stands: every part column, `added_via = 'owner'`, `added_at` = the lead's created time. Their open visits (Scheduled, Confirmed, Checked In) that they host get an owner row `visit`, so nobody loses a visit they are about to take. If the admin's list does not include them, the part is created as `removed`.
2. Each new person gets a fresh part: stage Not Contacted, no tags, no result, no notes. Requirement fields and email are copied, because they are facts about the customer. The enquiry text is copied to notes only when nobody has worked the lead yet (no activity with an actor).
3. Main person: the one chosen, else the current owner if still on, else the first in the list. `leads.owner_id` is set. `presales_id` is not touched.
4. Each new person's part is scored, gets "New lead assigned" (same words as today), and `users.last_assigned_at` is set.
5. Activity with no owner row and the admin as actor: type `assign`, title "Shared with 3 people", names in the body. Only admins can see such a row. Audit `lead.share`.

Everyone else who worked the lead before (a former owner, a pre-sales person) loses it, as on a reassignment. The admin sees them on the people page under "Earlier".

Approval requests made before the first share by anyone but the owner (their manager, an admin, or a colleague who gets a part now) get the owner row `approval` of the owner: they were asked on the owner's deal and stay on the owner's page, with `requested_by` named as before. Whoever asked always reads their own request (`workSql` for approvals: `requested_by` is one of the viewer's people).

### 8.4 Adding, removing, changing, moving

- **Add:** as step 2 above. Someone removed before gets their old part back, open, with their old work. Over the limit: 409 "At most 5 people can work one lead."
- **Remove:** status `removed`, `calls.pending = 0` for their calls on this lead (else the calling page would hold them on a lead they cannot open). Their work stays for the admin. They are not told, as today. Removing the main person needs a new one: given, else the oldest active part. The last active person cannot be removed: 409 "Keep at least one person on this lead."
- **Change project:** only the part. Work already done keeps its own project.
- **Change main person:** `owner_id`. From then on they see the chat. Names of others in old messages show as "Office".
- **Move a part** (`movePart`, A to B): used by hand-off, a manager's reassign and absence. If B is not on the lead: B gets a part with A's project, stage, lost reason, heat, tags, requirement fields and PAN and Aadhaar numbers, and A's upcoming visits (`host_id` and owner rows change). Notes, calls, results and history are not copied. If B is already on the lead: nothing is copied and nothing is said. If A was the main person, B becomes it. The number of people does not change, so the limit is not checked. What becomes of A's part and of A's follow-ups, requests and files is the rule of any other lead (who is its pre-sales), written out in 8.5 under **The hand-off chain**: A stays as `closed`, `handed_over` when A reads the lead as its pre-sales from now on, else A is `removed` and what A had on the lead goes to B.
- **Hand off** (`POST /leads/:id/handoff`): `movePart(..., 'handoff', note)`, then the stage: at least Qualified. In that order, so the two lines read "Assigned to <name>" and then "Stage: ... → Qualified", as on any other lead. The note is the body of the "Assigned to" line, an activity of the person handing off that the receiver reads under their name (`activity_seen`). The stage is set for whoever still reads the lead (`changeStage` sets both ends of a chain), else for the receiver. When the receiver was already on the lead, the note stays with the telecaller (admins can read it) and the receiver gets no alert, because an alert would give the colleague away. Same answer `{ "ok": true }` whether or not the receiver was already on the lead.

### 8.5 `POST /leads/assign` on a shared lead

- Admin: the chosen person is added if needed and becomes the main person. The others stay. No protected-lead question.
- Anyone else with `lead.reassign`: `movePart` from the part they see to the chosen person. Team limit and protection run on the view as today. If the chosen person is already on the lead, answer ok and change nothing.
- `POST /leads/auto-distribute` only takes leads with no owner, so it never meets a shared lead.
- **The hand-off chain** (`chainOf`). A lead that is handed over, passed on and given back is ONE lead going on, for the person who gave it and for whoever has it. On a lead with one owner these are its pre-sales and its owner, and both read everything on it. Here:
  - **Who stays.** The *giver* is whoever reads the lead as its pre-sales after the move: a telecaller whose lead goes to someone who is no telecaller (by hand-off, or taken by a manager), or anyone who hands off a lead that had no pre-sales yet (`presales_id = COALESCE(presales_id, owner)`), and again after it came back to them. Their part is `closed`, `handed_over`, with a `handed_to` row naming the *holder*. Anyone else who passes the lead on is `removed`: a closing manager who got it from a telecaller and hands it on no longer has it, as on any other lead (404), and the giver's `handed_to` row then names the new holder; the giver reads the "Assigned to <name>" line of that move (`activity_seen`). A manager who hands off a lead their own person handed over before (`POST /leads/:id/handoff` on a part that is `handed_over`) passes on the holder's part in the same way; to the holder themself it changes nothing. Passed on to a telecaller, that one is the pre-sales and the giver is `removed` too.
  - **The link** (`chainLinkSql`): giver `closed`/`handed_over`, holder not `removed` and named by the giver's `handed_to` row, the holder's part has a `part_from` row and `added_at >= ` the giver's `closed_at` (both are written with one time stamp in `movePart`). A receiver who had a part of their own all along has neither, so that part is in no chain and stays fully apart: nothing below reaches it, in either direction. The clock cannot say so when two people hand to the same person within one second, so `movePart` and `passOnAgain` also write it down: a `handed_apart` row on the giver's part naming that receiver, and `chainLinkSql` refuses such a pair. When that receiver's own part later moves on, the giver's `handed_to` row is left alone and nothing changes on the giver's pages. A part put back on the lead by an admin loses its `part_from` row.
  - **One part going on.** Whatever is written to one end is written to both (`setPart`, `CHAIN_COLUMNS`): stage and lost reason (Booked as well), project, tags, last result, email and the requirement fields, PAN and Aadhaar numbers. `changeStage` on either end therefore sets both, and a visit booked on the giver's part moves both to Site Visit Scheduled. The temperature set by a person is set on both, and both are scored together (`rescore`, `setPartTemperature`). Notes typed on the lead (`notes`, `profile`) stay with who wrote them. An edit by either end counts as the main person's for the copy to the lead row when either end is the main person.
  - **Every line is on both ends.** A line logged for either end gets an `activity_seen` row for the other (`logActivity`, `quietRow`): the holder reads what the giver and the giver's manager do, the giver reads what the holder does, each under the writer's name. Lines from before the hand-over reach the holder only as far as they are about what came with the lead (`showLines`: stage, open visits and follow-ups, a flat on hold).
  - **A booking is one booking.** Asked for by, or for, the giver it is booked for the holder (`bookingPerson`); the giver's part reads Booked and stays as it is (no "Lead closed", requests of theirs stay open, `turnDownOthers`); neither end can change the stage of a booked lead (`checkLeadStage`); a flat either end holds can be booked for the deal (`assertOwnHold`). Both ends read the booking and the flat (`workSql` for `bookings` and `units`).
  - **Follow-ups, visits, requests, files, flats and bookings are read by both ends** (`workSql` for `tasks`, `site_visits`, `approvals`, `documents`, `bookings`, `units`): the holder reads the giver's, the giver reads the holder's made since the hand-over (a flat has no time of its own: one on hold or booked for either end is the lead's). Nothing is copied, so each follow-up is there once: a follow-up stays with who set it (it stays in their own list and is due for them, `liveTaskSql`), the other end reads it on the lead and can finish or move it, and a manager who sees both sees it once. What the holder writes about a visit since the hand-over (rating, feedback, next step) is read by the giver too, as the pre-sales of any other lead reads it (`visitWordsSql`); never by anyone outside the chain. A visit that is moved takes its open "Site Visit" follow-up along, whether that is with whose visit it is, the other end, or whoever the visit came from.
  - **Added on the giver's part after the hand-over** (by the giver or their manager): a follow-up is for the holder (`createFollowUp`), as on any other lead where it goes to the owner; so it is not in the giver's own list. A visit has the holder as host and owner row `visit`, with a `visit_from` row of the giver: it reads as a visit handed over with the lead, so the giver keeps seeing it and the credit for booking it, and its "Site Visit" follow-up is the holder's. Every line logged on the giver's part gets an `activity_seen` row for the holder (`logActivity`), who reads it under the writer's name. When the lead was handed to someone with a part of their own all along, the visit and follow-up stay the giver's and the admins get "Site visit needs a person".
  - **Passed on by someone who does not stay** (`carryWork`): their follow-ups (finished ones too), requests for approval, files, past visits, flats on hold and bookings become the receiver's (owner rows `approval`, `document`, `unit`, `booking`, `visit` with a `visit_from` row of theirs; `tasks.owner_id`). Visits still ahead are handed over as before. `requested_by`, `uploaded_by` and `created_by` stay, and so does the credit for a sale (`booking_credit`, section 7).
  - **Names.** Each end reads the other by name (`knownSql`: `part_from`, `presales`, `handed_to` rows, anyone whose line they were shown, and anyone who got the lead after they handed it over). "Office" never stands for someone the lead went through.
  - **Protection and credit.** A follow-up of either end protects the lead for a move of the holder's part (`protectionOf`). A telecaller who is the giver is credited for a visit booked for the holder since the hand-over (`visitCredit`) and for a stage line of the chain (`stageCredit`, section 14), as the pre-sales of any other lead is.
- **Giving back:** when the chosen person handed the lead over, or had it taken by their manager (their part is `closed`, `handed_over`, and its `handed_to` row names the holder), the holder's part moves back to them: their old part opens again with the holder's stage, project, heat and tags, they read "Assigned to <name>" and get the usual alert, and the holder's part is `removed`. The same for an admin's assign: the returning person takes the place the holder had, so they are the main person only where the holder was, and whoever else is the main person keeps it and their chat. Because the holder loses the lead, the admin is asked for a reason when the holder's part is protected, and "Protected lead moved by a manager" is logged for the holder's part and shown to the returning person, as on any other lead. Never ok with nothing moved in this case.
- **Whose line "Protected lead moved by a manager" is** (`assignLeads`): the part that really moved. That is the part of whoever has the lead when it did move (its status changed): they, the new person and the pre-sales of that chain read it. When the manager's own person had handed the lead to someone with a part of their own, nothing of that person's moves (`passOnAgain` only tells the admins): the line, with the reason the manager typed, is on the lead of the person who handed it over and nowhere else. The colleague, and whoever that colleague has their lead from, read nothing.
- **What comes back with it** (`returnWork`): everything done on the lead since the returning person handed it over, by everyone who had it in between: the last holder, whoever that one got it from (`part_from`), and so on back to the returning person. Nothing from before a holder had the lead, which may be a part of the holder's own (then only what is strictly later than the hand-over, and nobody further back).
  - Their timeline lines (notes, calls, results, requests, "Assigned to") get an `activity_seen` row for the returning person, who reads them under the writers' names. They stay those people's lines for the admins.
  - Their approval requests and files get the owner row `approval` / `document` of the returning person, so a pending request is on their page and their manager's. `requested_by` stays, and is named to them.
  - A booking made while the lead was away gets the owner row `booking` of the returning person (the credit stays, section 7), and a flat a holder has on hold the owner row `unit`. The PAN and Aadhaar numbers come back as the holder left them.
  - Visits: one that came from the returning person (`visit_from` row of theirs) is theirs again with the `visit_from` rows of everyone in between removed, so it counts as booked by them whoever checked the customer in. One a holder booked gets the owner row `visit` of the returning person and a `visit_from` row of that holder: host-based numbers stay the holder's, and a telecaller's visit target also counts a visit that is theirs now and was booked by someone who is no telecaller (`visitCredit`), as the owner of any other lead is credited. An open visit gets them as host.
  - Follow-ups: those set while the lead was away become the returning person's (`tasks.owner_id`; whoever set them is off the lead). Their own never left them. Each is there once.
- **A do-not-contact mark of the holder goes back with the lead:** a holder whose part is `closed` with `do_not_contact` or `wrong_number` can still give the lead back, and so can an admin or the first person's manager. The returning part is then `closed` with that reason and `do_not_contact = 1`, the holder's part `removed`, and where the holder was the main person the returning person is. Such a part moves to nobody else (422 "This contact is marked do not contact.", also when the giver or their manager asks).
- **A do-not-contact mark of the giver** on their handed-over part is their own (`do_not_contact = 1`, the part stays `handed_over`): the holder does not read it. With the mark on they can still take the lead back (their part is then `closed`, `do_not_contact`, and they are the main person where the holder was) or give it to someone else (the mark stays on their part, the receiver gets the holder's part as it is). So can their manager. Never ok with nothing moved, never 403.
- **A manager whose own person handed the lead outside the team** (the only part they see is `closed`, `handed_over`; the holder is not theirs to see) assigns it as that person could (`passOnAgain`): back to that person, to themself or to someone else of their team. The holder's part moves when the two are one chain, however many people had the lead in between; when the holder had a part of their own all along, the admins are told. Never ok with nothing moved, never 403 "This lead is not assigned to you."
- **Lines of someone who gets a part later** (`activity_kept`): whatever the people on the lead could read of that person stays readable to them under the same name. Only what the person writes from then on is their own.
- **Roles in `flags.callers` and the call warning** for anyone but an admin: first the owner and pre-sales of the viewer's own view of the lead (so the person a lead was handed to, or who took it, is "owner" as the page header says), then `partRole`: owner or pre-sales for a person whose part the viewer may read, by person or (site head) by project. Anyone else has no role.
- **A note, call or file with no person named**, by someone who has no part and reads exactly one part (the owner's manager, a site head; the two ends of one chain count as one, and it goes to whoever has the lead): it is logged for that part, a call moves that part's stage and last result, and a file gets the owner row `document`, as on any other lead. With several parts in sight, or for an admin, it stays the writer's own.

### 8.6 New leads by rule

`ingestLead`, only when it creates a lead, the input has no `owner_id`, routing is on and a rule matched:

- mode `selected` or `on_duty` and sharing is on: pick the people (`selected`: the active people on the rule, those on duty first, cut to the limit; `on_duty`: 8.1). The main person takes turns with `next_index`, or is the one marked `is_main`. Insert the lead with that `owner_id`, `presales_id` when they are a telecaller, then `shareNewLead` inside the same transaction. `notes` of every part = the enquiry text. One or no person found: a normal lead.
- the same modes while sharing is off: `selected` behaves as `round_robin`; `on_duty` behaves as if no rule matched people (`nextTelecaller`), keeping the rule's project.
- `runWorkflows('lead_created')` runs once, after the commit.
- The line "Assigned by mapping: <rule>" that every lead from a rule has is written once, after the share, and read by everyone on the lead, as how the customer came in is (`workSql`, `RULE_LINE`). It has the actor it has on any other lead (nobody, or the admin who entered the lead); a member of staff who typed the lead in is not named on it, as on their "Lead created" line. The rule's name names nobody. "Shared with N people" stays for admins only.

`POST /routing/apply` shares waiting leads by the same rules. It never writes "Assigned by mapping": a waiting lead it gives to one person gets "Assigned to <name>" with the body "Rule: <rule>", and one it gives to several people gets no line for them (section 23).

---

## 9. API

All new routes live in `server/routes/crm.ts` (CORE). For anyone who may not use them the answer is the app's plain 404 `{ "error": "Not found." }`, the same for a shared lead, a normal lead and an unknown id. Never 403, never "switched off", because that would tell a caller the feature exists.

| Route | Who |
|---|---|
| `GET /api/shared-leads/settings`, `PUT` | admin |
| `GET /api/shared-leads/people-options?lead_id=5` | admin |
| `POST /api/leads/share` | admin, sharing on |
| `GET /api/leads/:id/people` | admin; or a non-admin who can see at least one part that is not their own |
| `POST /api/leads/:id/people` | admin, sharing on |
| `PATCH /api/leads/:id/people/:userId`, `DELETE` | admin |
| `POST /api/leads/:id/stop` | admin |
| `GET /api/leads/:id/work` | as `GET .../people` |

**Settings**
```json
PUT /api/shared-leads/settings
{ "enabled": true, "max_people": 5, "gap_minutes": 60, "daily_limit": 3 }
200 { "ok": true, "settings": { "enabled": true, "max_people": 5, "gap_minutes": 60, "daily_limit": 3 } }
```

**People to choose from**
```json
GET /api/shared-leads/people-options?lead_id=5
{ "max_people": 5, "on_duty_count": 4,
  "people": [ { "id": 7, "name": "Asha", "role": "telecaller", "on_duty": true, "open_leads": 41,
                "projects": [ { "id": 2, "name": "Skyline" } ], "default_project_id": 2, "on_lead": false } ] }
```

**Share one or many**
```json
POST /api/leads/share
{ "lead_ids": [5, 9], "to": "selected", "main_user_id": 7,
  "people": [ { "user_id": 7, "project_id": 2 }, { "user_id": 8 } ] }
200 { "ok": true, "shared": [5], "people": [7, 8],
      "skipped": [ { "lead_id": 9, "name": "Rahul Shah", "reason": "This lead is booked." } ] }
```
`"to": "on_duty"` needs no `people`. 1 to 200 leads. A lead that is already shared gets the missing people added. One transaction per lead, so one bad lead does not undo the rest. After a bulk share each person gets one alert: "12 leads assigned to you".

**The people page**
```json
GET /api/leads/5/people
{ "lead": { "id": 5, "name": "Rahul Shah", "stage": "Site Visit Scheduled", "stopped": false, "main_user_id": 7 },
  "can_edit": true, "sharing_on": true, "max_people": 5,
  "safety": { "gap_minutes": 60, "daily_limit": 3, "calls_today": 2, "last_call_at": "2026-12-26 06:10:00",
              "last_caller": "Asha", "next_free_at": "2026-12-26 07:10:00" },
  "people": [ { "user_id": 7, "name": "Asha", "role": "telecaller", "main": true, "status": "active",
      "closed_reason": "", "closed_at": null, "added_at": "2026-12-25 05:00:00", "added_via": "rule",
      "project": { "id": 2, "name": "Skyline" }, "stage": "Site Visit Scheduled", "lost_reason": "", "temperature": "Hot",
      "score": 78, "labels": ["Investor"], "last_result": "Interested", "first_response_minutes": 6,
      "calls": 4, "connected": 3, "talk_seconds": 512, "last_call_at": "2026-12-26 06:10:00", "recordings": 2,
      "visits": 1, "next_visit_at": "2026-12-28 05:30:00", "next_follow_up": { "id": 91, "type": "Call back", "due_at": "2026-12-27 04:30:00" },
      "held_until": null } ],
  "earlier": [ { "user_id": 12, "name": "Meera", "calls": 1, "talk_seconds": 40, "last_at": "2026-12-20 08:00:00" } ] }
```
For a manager: only the parts and `earlier` people they may see, `can_edit: false`, and no `safety`, `max_people`, `sharing_on` or `main_user_id`. Nothing says that others exist. For a lead that is not shared an admin gets one card, made from the lead and the people who worked it, with `"shared": false`, so the page can offer "Share".
Calls, connected and talk time use the same rule as `GET /leads/:id/calls`: company-phone calls, plus CRM calls no phone reported, each once.

**Add, change, remove, stop**
```json
POST   /api/leads/5/people            { "people": [ { "user_id": 8, "project_id": 3 } ] }
PATCH  /api/leads/5/people/8          { "project_id": 3 }  or  { "main": true }  or  { "status": "closed" }  or  { "status": "active" }
DELETE /api/leads/5/people/8?main=7
POST   /api/leads/5/stop              { "on": true, "reason": "Asked us to stop" }
200    the same body as GET /api/leads/5/people
```
`status: "active"` while the lead is stopped or booked: 409 "This lead is stopped. Undo Stop everyone first." or "This lead is booked."

**One timeline**
```json
GET /api/leads/5/work?person=7&before=18233&limit=100
{ "rows": [ { "id": 18210, "type": "note", "title": "Note added", "body": "Wants a high floor", "created_at": "2026-12-26 06:12:00",
              "actor_id": 7, "actor": "Asha", "for_user_id": 7, "for": "Asha" } ], "more": false }
```
`person` left out: everyone the viewer may see. Rows of type `phone_call` and `recording` are left out, because the page mixes in `GET /leads/5/calls?person=7`, which has the recordings. For a manager `actor` goes through `personSql`.

**Changed answers**
- `GET /leads` (admin): `shared`, `people`. `GET /leads/:id` (admin): `lead.shared` and `can_share`. For everyone else no new field.
- `GET /leads/:id/calls` accepts `person` (used only when visible to the viewer, else ignored). Each `recording` gains `can_play`. On a shared lead `can.listen` is true for someone without the permission when every call in their view is their own, so app 3.1 shows the player.
- `GET/POST/PUT /routing/rules`: `mode` also `selected` and `on_duty`; `people_projects: [{ "user_id": 7, "project_id": 2, "is_main": true }]`; `user_ids` may be empty for `on_duty`.

---

## 10. Notifications

Same words as today for callers. Anything that says more goes to admins only.

| Event | To | Title and body |
|---|---|---|
| Put on a lead (by hand, rule, move) | that person | as today: "New lead assigned" or "Lead assigned to you", customer name |
| Customer enquires again | each open part's person | as today: "Existing lead enquired again" |
| Lead turned hot | the person whose part turned hot | as today |
| New WhatsApp message, bot is done, wants a visit | the main person while their part is active, else admins | as today |
| Message on a number that belongs to someone else | admins only | "New WhatsApp message" |
| Missed call, callback task | the person who was called when they are on the lead, else admins only | as today |
| Hot lead heard on a call | managers above the person who made the call (not above the owner) | as today |
| Payment overdue | the person the booking counts for | as today |
| Booking request | nearest approver above the requester; none: admins and the site heads of the flat's project only (not every sourcing manager) | as today |
| Part closed by a booking or by an admin | that person, bell only, no phone alert | "Lead closed", "<customer>: this lead is closed." |
| Pending request turned down by another booking | the requester | "Booking request closed", "<customer>: this lead is closed." |
| Do not contact by a caller | admins | "Do not contact marked", "<customer>: <caller> marked their part do not contact. Nobody else was stopped." |
| Wrong number | admins | "Wrong number marked", "<customer>: <caller> says the number is wrong. Nobody else was stopped." |
| Own mark removed | admins | "Do not contact removed", "<customer>: <caller> opened their part again." |
| Booked | admins | "Shared lead booked", "<customer>: booked by <name>. The other parts are closed." |
| Booking cancelled | admins | "Shared lead booking cancelled", "<customer>: you can open the other parts again." |
| Main person's part closed | admins | the line above plus "Choose a new main person." |
| Removed from a lead | nobody | |

`notify`, `alertUser`, quiet hours, sounds and push stay as they are. `tellAdmins` uses kind `team`. Its titles are not in the spoken dictionary, so nothing new is read aloud. The web and app may keep notification text on the phone, so no notification to a caller may ever name another person on the lead.

---

## 11. Hints that must go silent for callers

On a shared lead, for everyone but an admin. All in the server; the screens then have nothing to show.

| Hint today | Where | Now |
|---|---|---|
| "Called by 3 people", "3 people working this lead" | `leadFlags().callers` | Only people in `workPeople` (a caller: at most themself, so no tag) |
| "Several callers" filter and "12 leads called by several people" | `flagFilter('callers')`, `several_callers` | Counts only visible people's rows |
| "Rahul is on a call with this lead now", dots, "is also here" | `livePeople`, `/leads-live`, `/presence`, `live` fields | Empty, except visible team members for a manager. A caller's own heartbeat is still accepted |
| "Call anyway?", "called this lead 12 min ago", "belongs to Priya" | `callWarning`, `/recent-callers` | `{ "warning": null, "recent": [], "live": [], "owner_name": <self> }` for every non-admin |
| "Called despite warning" note | `/call-anyway` | Answers 201, writes nothing |
| "Enquired 3x" | `leadFlags().enquiries` | Counts only rows visible by `workSql` (customer enquiries, not a colleague typing the lead in) |
| Last comment, last person | `GET /leads` | Own only |
| "Follow-up scheduled" protection | `protectionOf` | Own follow-ups only |
| Missed call "needs callback" turning off | `UNRETURNED_MISSED_SQL`, `needs_callback` | On a shared lead only a later answered call by the same employee counts |
| Not offered because called in the last 4 hours | `/dialer/next` | Own calls only |
| Customer name on a held or booked flat | `GET /projects/:id/units` | `lead_id` and `lead_name` are null when the hold or booking is not visible work. `held_by_name` stays (it says nothing about this customer) |
| Same Aadhaar, "already on this lead", "already waiting for approval" | kyc, phones, approvals | Kyc: own copy. Phones: 6.2. Approvals: that text is about the flat, not the customer, so it stays |
| Last activity, score, heat, stage moving by themselves | the lead row | Own values |
| Names in wa_opt_in_source, "Assigned to X" lines, merge notes | lead, timeline | Section 4; rows of type `assign` and `merge` have an actor who is not visible, or none, so `workSql` hides them |
| Broadcast audience by stage or tag | `/campaigns/preview` | Section 15.4 |
| SSE events | `/events` | No change: events carry a topic only, and `leads` fires for every change in the company |

---

## 12. Queue order and silent limits (CALLS)

- `GET /dialer/next` and the fresh tab of `GET /queue` put `heldSql(user.id)` first in `ORDER BY`. A held lead goes to the end. It is never hidden, never refused, and `remaining`, the tab counts and `why` do not change. If only held leads are left, one is offered.
- A shared lead is **held** for a person when another person on it (any user but this one): has a call waiting for its result from the last 15 minutes; or called (calls, phone_calls outgoing or answered, activities type `call`) in the last `gap_minutes`; or when all calls to this customer today, by anyone, are `daily_limit` or more (India day; company-phone calls plus CRM calls no phone reported).
- `/dialer/next` also remembers in memory who was last offered each shared lead. For 3 minutes it counts as held for the others, so two people pressing Next together do not both get it.
- Opening the lead and pressing Call always works. No message, no count, no colour.
- Only an admin sees the numbers, in `safety` and `held_until`.
- Fresh enquiries: use `l.given_at` instead of `l.created_at` in `FRESH_SQL`, so a lead shared later is fresh for the new person. On other leads `given_at` is `created_at`.

---

## 13. Response alerts, idle alerts, reminders (SALES: `scheduler.ts`)

- `checkResponseSla`, `checkInactiveLeads`: today's queries add `NOT EXISTS (member row)`. A second pass does the same steps over `lead_members m JOIN leads l`, for `m.status = 'active'`, with `m.stage`, `m.first_response_at`, `m.last_activity_at`, `m.sla_*`, `m.inactive_alerted` and `m.added_at` in place of the lead's columns, and `m.user_id` in place of the owner.
- The clock starts at `MAX(m.added_at, heldUntil)`. While a part is held, its steps wait. So nobody is told to hurry while the queue is holding the lead back.
- Step 2 goes to the person and the nearest manager above them; no manager: admins only. Step 3 goes to admins and to site heads whose projects include `m.project_id`.
- Auto-reassign of idle leads skips shared leads.
- Follow-up reminders, overdue alerts and the morning summary add `liveTaskSql('t')`. Escalation without a manager goes to admins only on a shared lead.
- Visit reminders to the customer use `partLead(v.lead_id, <visit's person>)`, so the project and staff name are right, and stop when that part is closed.
- The drip (`sendFollowUpDrips`) stays per lead: it reads the summary and belongs to the main person's chat. Skip a shared lead whose main part is not active.

---

## 14. Reports, targets and credit (SALES)

- **Per-person lead numbers** (leads held, new leads, open leads, response time, hot, stage counts per person) read `LEAD_PEOPLE_SQL` in place of `leads.owner_id`. A shared lead counts once for each person on it. New = `given_at` in the period.
- **Company numbers** (funnel, sources, campaigns, cost per lead, new leads, revenue) read the lead row for an admin: one customer, one lead. For anyone else they read `leadView`.
- **Visits** count for the person who booked it (a telecaller's own target also counts visits on a lead they handed over, section 8.5): `COALESCE(owner row 'visit', created_by, host_id)` on a shared lead. Today's `host_id` rule stays on other leads. Because `host_id` is set to the booker on shared leads, most queries need no change.
- **Bookings** count for `BOOKING_PERSON_SQL`:
  `CASE WHEN <shared> THEN COALESCE(<owner row 'booking_credit' of b>, <owner row 'booking' of b>) ELSE l.owner_id END`.
  A booked lead that moves on inside its chain takes the `booking` row along; the sale stays with who was credited when it was approved (`booking_credit`, section 7).
  The person credited is the requester when they are on the lead. When a manager who is not on the lead asked for it, it is the person they asked for. A direct booking by an admin: `person_id`, else the main person.
- `TELE_LEAD` (owner or pre-sales) stays for other leads. On shared leads use the credited person, and for "qualified" (`stageCredit`) the person behind the stage row or anyone the row was shown to with the lead (`activity_seen`: the other end of a hand-off chain, the person a part moved to), as long as they still have a part on the lead: any other lead credits its owner and pre-sales, and nobody who no longer has it.
- Calls, talk time, messages and follow-ups are already counted by the person who did them. Follow-ups add `liveTaskSql`.
- `TOUCHES` (management.ts) joined to leads for a non-admin adds `workOn(user, 't.lead_id', 't.user_id')`.
- Call lists: "interested", "untouched" and people counts use the view for a non-admin. Shared leads leave a list's re-split and idle moves alone.

---

## 15. Other subjects

### 15.1 Merge (CORE)
If either lead is shared only an admin may merge; others with `lead.delete` get 403 "Ask an admin to merge these leads." Same text for delete ("Ask an admin to delete this lead."). In the transaction, before the generic table loop: `mergeSharedLeads(keep, merge)`. If only one is shared, first give the other lead's owner a part on it (`added_via = 'merge'`, made as in 8.3 step 1). The same person on both leads: keep the row of `keep`; take the further stage, the earliest `added_at` and `first_response_at`, the latest activity, tags of both, notes joined; delete the other. Then the loop moves the rest (`lead_members` and `lead_work_owner` both have `lead_id`). Delete rows of `lead_members` still on the merged id. Then `rescore` and `syncSharedLead`. More than `max_people` after a merge is allowed. The merge activity has no owner row, so only admins read it.

### 15.2 Erase, delete, restore, export (CORE)
Erase calls `eraseSharedLead`: clears email, notes, labels, profile, requirement, kyc and temperature_note on every part and closes them. Delete and restore leave parts alone. Exports use the view: a caller's file has their own stage, project and own name under "assigned_to". `GET /leads-deleted` leaves shared leads out for a non-admin.

### 15.3 Duplicates, re-enquiry (CALLS, CORE)
Duplicate groups are built from `leadView`, and the cache key is `v.from`. The Duplicates page shows the viewer's own stage and owner. Re-enquiry on a shared lead from a channel (no actor): one `enquiry` activity `{ for: 'everyone' }`, an empty email on the lead and on parts is filled, each open part's person is told. When a staff member types in an existing number: the row belongs to them only (their own `workSql`), nobody else is told, and the answer to them is the same `{ id, duplicate: true }` as today.

### 15.4 WhatsApp and chat (CHAT_AI)
- The chat is `wa_messages` by `workSql`. `GET /inbox` needs no more than the view, because `last_message_at` is NULL for the others; its `last_body` and `last_direction` subqueries add `workSql(user, 'wa_messages', 'm')`.
- `GET /inbox/:id` for someone without the chat: 200 with `messages: []`, `window_open: false`, `blockers: ["WhatsApp is not available for this lead."]`. Every send route (text, template, brochure, media, AI suggestion): 422 with that text. Put this check in one helper `assertChat(user, lead)` in `whatsapp.ts`.
- Sender names go through `personSql`. Notes in the thread add `workSql(user, 'activities', 'a')`.
- **Automatic messages for someone else's visit:** `sendAutomation(key, partLead, vars)`. When `lead.owner_id` differs from the stored owner: write owner rows for the message and its activity, and do not touch `leads.last_message_at`. Else the main person's chat would jump up for no reason they can see. `{{agent}}` and `{{project}}` come from the part.
- **A number that belongs to another person** (`wa_numbers.user_id` set and not the main person): keep the message, do not change `unread_count`, `last_message_at` or `last_inbound_at`, tell admins only. STOP on any number still stops the whole customer.
- `logActivity` calls in this file pass `{ for: <main person> }` unless the actor is on the lead.
- The bot saves project, size, time and budget to the lead and to the main person's part only. Its language-based reassign skips shared leads.
- **Broadcasts:** `segmentLeads(segment, creatorId?)` reads the creator's `leadView`, so stage and tag filters use their own values. On shared leads only the main person's chat (or an admin's broadcast) may be reached; the rest simply do not match.
- Monitor pages: `workSql` on messages and on the activity feed for a non-admin.

### 15.5 Workflows (SALES)
- `stage_changed`: called by `changeStage` with the person. Conditions run on `partLead`. Occasion starts with `u<id>:`. `create_task`, `add_label`, `notify_owner` act on that part. `send_template` runs once per rule, lead and stage (occasion `<stage>`), so a customer never gets it five times.
- `lead_created`: conditions on the lead. `create_task`, `add_label`, `notify_owner` for each active part; `send_template` once.
- `lead_idle`: per active part with its own `last_activity_at`; raw leads exclude shared.
- `assign_owner` does nothing on a shared lead.
- "Rule ran" is logged `{ for: person }`.

### 15.6 Absence hand-over (SALES)
- Follow-ups only: those on shared leads stay with the absent person. The customer still has other callers. Moving them would show the stand-in a colleague's work.
- "Hand over leads": for each open part of the absent person: other active people are on the lead: leave it. Nobody else: `movePart(..., 'handover')`.
- The answer to an admin adds `shared_kept: <number>`. A manager's answer does not mention it.

### 15.7 Meta feedback (SALES)
Works from the summary, so no change: the furthest stage counts, and "Lost" is sent only when every part is Lost. Add a test.

### 15.8 Assistant, Claude connector, AI summaries (CHAT_AI, CALLS)
- Every look-up runs as the person asking, on `leadView`, `viewLead` and `workSql` (section 18). The connector uses the same tools, so nothing extra there.
- Change tools go through `leadWrites.ts`, so they write to the part. For an admin on a shared lead, a change that needs a person answers "This lead is shared. Open it and choose whose part to change." The confirm card uses view values only.
- `leadContext(lead, viewer)`: messages and activity through `workSql`; without the chat the prompt has no messages.
- Call AI: results follow the recording's person. The "AI call summary" activity gets an owner row for that person. The prompt's project is the part's project. Suggested heat goes to the part. "Apply to lead" writes part fields (`updatePart`).
- AI chat history is each person's own. Nothing changes.

### 15.9 Live events
No payload change. Keep sending `leads` to everyone. Never send an event only to the people on a shared lead: that pattern would itself be a hint.

---

## 16. Route table

Codes for "what a member gets":
**V** own values through `leadView`/`viewLead`. **W** own child rows through `workSql`. **P** writes to their own part. **T** numbers per person, no lead named. **A** admin only, member gets the refusal shown today or a plain 404. **N** no lead data, no change. **B** the customer's public booking page.
"Convert" means: replace `leadScope`, `visibleLead`, `workableLead` as in section 3 and add the filters named.

### crm.ts (CORE)
| Route | Member gets | Change |
|---|---|---|
| GET /leads | V W | Convert; section 5; flags and live by viewer |
| GET /leads-campaigns | V | Convert |
| GET /leads-live | empty for shared | `livePeople(ids, id, user)` |
| GET /leads/export | V | Convert |
| POST /leads | V id only | Duplicate rule 15.3 |
| POST /leads/import | N | Re-enquiry rule only |
| GET /leads/:id | V W | Convert. `calls`, `documents`, `booking`, `timeline`, `tasks`, `visits`, `approvals` each add `workSql`; `caller`, `actor`, `owner_name`, `uploaded_by_name` use `personSql`; `project` is the part's |
| PATCH /leads/:id | P | 6.2, 6.3 |
| POST /leads/:id/manager-note | own row | `viewLead` |
| GET /leads/:id/recent-callers, POST call-anyway | silent | Section 11 |
| POST /leads/:id/presence | `live: []` | `viewLead`, `workLead`, viewer |
| POST /leads/:id/stage, call, note, tasks, labels, handoff | P | 6.2, 8.4 |
| POST /leads/assign, auto-distribute | P (managers) | 8.5 |
| DELETE /leads/:id, POST restore, erase, merge | refusal text 15.1 | Admin only on shared leads |
| GET /leads/:id/matches | V | `viewLead` |
| GET /projects/:id/buyers | V | `buyersFor(id, leadView(user))` |
| GET /leads-duplicates, POST dismiss | V | CALLS converts the service; dismiss uses `viewLead` |
| GET /followups, /followups/summary | V W | `followUpScope`: view + `workSql(tasks)` + `liveTaskSql`, also for managers; approvals and visits counts add `workSql` |
| POST /tasks/:id/snooze, complete | W P | `canSeeWork`, same 404 |
| POST /leads/:id/ai/draft, summary | V W | Pass `req.user` to ai.ts |
| GET /directory, PUT /labels | N | |
| New routes of section 9 | A or managers | New |

### routing.ts (CORE)
| Route | Member gets | Change |
|---|---|---|
| GET /routing, POST/PUT/DELETE /routing/rules | A (settings.manage) | New modes, `people_projects`. A non-admin with settings.manage may save only the old modes: the new modes answer 400 "Choose how leads are shared out." and are shown to them as `round_robin` |
| POST /routing/apply | A | 8.6 |
| GET/PUT /routing/feedback, POST feedback/send, /meta-pages* | N | |

### scoring.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| GET /leads/:id/score | V W | Factors and score for the part; events and suggestions `workSql`; `set_by` and `actor` by `personSql` |
| POST /leads/:id/temperature, /suggestions/:id/:decision | P W | `workLead`, `canSeeWork('lead_suggestions')`, same 404 |
| GET/PUT /scoring | A | |
| GET /hot-board | V W | Convert; task subqueries `workSql` |

### sales.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| GET /projects, POST, PUT /projects/:id | N | |
| GET /projects/:id/units | lead name only for own work | Section 11 |
| POST units, layout, bulk, import, PATCH /units/:id, POST /units/:id/release | N | |
| POST /units/:id/hold | P | `workLead`, do-not-contact check |
| POST /units/:id/book, POST /approvals | P | 6.2; admin `person_id`; `reviewersFor` rule of section 10 |
| POST /units/:id/customer | V | `workLead`. The line on the old customer's lead names no staff |
| GET /approvals | W | View + `workSql(approvals)`, also for reviewers |
| POST /approvals/:id/review | W | `viewLead` + `canSeeWork('approvals')`; `bookPart` |
| GET /visits | V W | View + `workSql(site_visits)`; `previous_visits` own; `booked_by`, `host_name` by `personSql` |
| POST /visits, checkin, confirm, reschedule, complete | P W | 6.2 |

### postsales.ts, payments.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| GET /buyer/:token | B | `contact` is whoever has the booked lead now on a shared lead (`BOOKING_HOLDER_SQL`) |
| POST/DELETE /bookings/:id/portal, GET /bookings, /bookings/:id, PUT schedule, POST handover | W | `bookingScope` = view + `workSql(bookings)`; `visibleBooking` adds `canSeeWork`. Payment Follow-up sees the bookings of their projects as today |
| POST /bookings/:id/cancel | A | `unbookPart` |
| POST /payments/:id/paid, GET/POST /payments/:id/followups, GET /payments/dashboard | W | Through `visibleBooking` and the same scope. Activities `{ for: <the booking's person> }` (`forBooker`: whoever has the lead now). Payment Follow-up reads those lines on the lead page (section 3.2) |
| GET /leads/:id/cost-sheet | V | `workLead` |
| POST /leads/:id/documents, GET /documents/:id/file, POST review, drive | W P | `documentFor` adds `canSeeWork('documents')`. Upload: `?person_id=`, and the one part a manager or site head reads (6.2) |

### insights.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| GET /reports, /reports/management, /reports/export | V T | Section 14 |
| GET /leads/export.xlsx | V | As the CSV |
| POST /leads/parse-xlsx, saved-filters*, GET /projects/:id/qr, /account/logins | N | |
| GET /performance, /targets, PUT /users/:id/target | T | Section 14 |
| POST /ai/ask, GET /brief, POST /ai/brief | V W T | `briefList` takes the view; visits, tasks and approvals add `workSql` |
| GET /leads/:id/next-action | V W | Tasks, visit, booking, documents own |
| GET /calendar | V W | View + `workSql` on tasks and visits |
| GET /leads-deleted | A for shared | Leaves shared leads out for a non-admin |

### admin.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| GET /dashboard | V W T | Convert every block; `activityCount`, trend, visits, tasks, approvals add `workSql`; leaderboard and top telecallers by section 14 |
| GET /leaderboard/today | T | Calls per name, no lead. No change |
| GET /audit | not default | For a non-admin with audit.view: leave out `lead.share`, `lead.people*`, `lead.stop*`, and rows whose entity is a shared lead unless the actor is in `workPeople` |
| GET /notifications, POST read, GET /events | own | No change |
| /auth/*, /meta, /security/*, /ad-spend, /users*, /settings*, /connections*, /ai-provider, /workflows*, /automations*, /reports/send-now | N or A | No change. `/auth/me` must not gain anything about sharing |

### workplace.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| /features, /bulletins*, GET /duty, PUT /duty/users/:id, DELETE absences | N | |
| POST /duty/absences | T | 15.6 |
| GET/PUT /leads/:id/kyc | own part | `viewLead`, `workLead`; `aadhaar_also_on` lists only leads the viewer can see on shared ones |

### erase.ts (SALES), growth.ts, partners.ts (SALES)
| Route | Member gets | Change |
|---|---|---|
| /erase/* | A | Booking erase: `unbookPart`; list erase "uncalled" skips shared leads; activities `{ for: person }` |
| POST /leads/:id/partner | V | `viewLead`. The partner is a fact about the customer |
| POST /commissions/:id/status, /redevelopment* | N | |
| GET /partners | V W | Convert; visits and bookings add `workSql` |
| POST/PUT /partners*, contacts | N | |
| POST /partners/:id/leads | V id only | Duplicate rule 15.3 |

### messaging.ts, control.ts (CHAT_AI)
| Route | Member gets | Change |
|---|---|---|
| GET /inbox, /inbox/:id | chat for the main person only | 15.4 |
| POST /inbox/:id/brochure, text, template, media | main person only | `workLead` + `assertChat` |
| POST /inbox/:id/simulate, /inbox-simulate-new | A | |
| /templates* | N | |
| POST /campaigns/preview, POST /campaigns, approve | V | 15.4 |
| GET /campaigns | T | Counts per broadcast. Visits and bookings counts for a non-admin add `workSql` |
| POST /ai/assistant | V W | `viewLead`, `askAssistant(..., user)`; own follow-ups add `liveTaskSql` |
| GET /conversations, /conversations/:id | W | `workSql(wa_messages)`; `other_numbers` and names filtered |
| GET /monitor | T W | `feed` adds `workSql(activities)` for a non-admin, names by `personSql` |
| /permissions*, /users/:id/permissions, /wa-numbers*, /media*, /ai/template | N | |

### aiExec.ts, aiAudit.ts, mcp/* (CHAT_AI)
| Route | Member gets | Change |
|---|---|---|
| POST /ai/converse, stream, /ai/jobs* | V W P | `orchestrator` lead on screen: `viewLead`; tools by section 18 |
| GET /ai/conversations*, /ai/actions*, /ai/commands*, voice, settings, usage | own | No change |
| /ai/approvals*, /ai/audit*, /claude-connector* | A | |
| POST /mcp, /oauth/*, /.well-known/* | V W | Read tools of section 18 |

### dialer.ts (CALLS)
| Route | Member gets | Change |
|---|---|---|
| POST /dialer/start/:id | P | `workLead` |
| GET /dialer/next | V W | Section 12; `last` adds `workSql(activities)`; a waiting call loads the lead with `viewLead`, and is skipped when that is 404 |
| GET /queue | V W | Convert; tasks and visits `workSql`, `liveTaskSql` |
| POST /leads/:id/touch | P | `markResponded(id, user.id)` |
| GET /dialer/lists, /lists/:id/setup, /people, POST /lists, PATCH, resplit, rejected.csv | V T | Convert; re-split excludes shared leads |

### account.ts (CALLS)
| Route | Member gets | Change |
|---|---|---|
| POST /leads/:id/dial | P | `workLead` |
| GET /calls/:id/recording | W | Own call only, else today's 404 "No recording for this call." |
| POST /leads/:id/google-contact | V | `viewLead` |
| All other /account/*, /google/*, /users/:id/reset-2fa | N | |

### callMonitor.ts, callSync.ts, callDelete.ts, callAi.ts (CALLS)
| Route | Member gets | Change |
|---|---|---|
| GET /call-monitor/overview, employees, export.xlsx | W T | `callWhere` adds `workSql(phone_calls)`; `CALL_FROM` joins the view for a non-admin, so visited and booked counts use the part |
| GET /phone-calls, queue, /:id | W | Same; candidates use the view |
| POST link, unlink, dismiss, restore, PATCH /phone-calls/:id | W | `viewLead`; note and tags only on a call the person may see |
| GET /call-recordings | W | `recordingFilter` adds `workSql(call_recordings)` |
| GET /leads/:id/calls | V W | Section 9; `next_follow_up` and `other_numbers` own |
| GET/POST/DELETE /leads/:id/phones | W P | 6.2 |
| /call-ignored-numbers*, /call-devices*, /call-device-reports*, /call-settings*, /call-access*, /call-app* | N | |
| POST signed-url, GET stream, GET play, POST flag | W | `listenable`: lead visible and `canSeeWork('call_recordings')`, else 404. Allowed with `recording.listen`, or without it when the lead is shared and the recording is the person's own. Move the permission check inside, so a stranger's id still answers 404 |
| DELETE recording, unflag, access, parked* | W | `filedRecording` adds `canSeeWork` |
| /api/call-sync/* | N | Sign-in, heartbeat and uploads say nothing about a lead |
| /call-delete/*, /call-trash* | W | Already limited to the person's employees; add `canSeeWork` |
| /call-ai/recordings/*, suggestions/* | W P | `recordingFor` adds `canSeeWork`. Own recordings may be read without `recording.listen` on a shared lead |
| GET /call-ai/jobs | W | View + `workSql(call_ai)` |
| /call-ai/status, settings | N | |

### Every other route
| Route | Member gets | Change |
|---|---|---|
| /webhooks/whatsapp, /website, /portal/:source, /google-ads, /telephony/:token, /meta-leads, /automation/marketing | not for staff | Section 17. The website, portal and Google answers stay `{ id, duplicate }` |
| /marketing/* (marketing.ts) | T, only with marketing permissions | No change. Numbers come from the summary row; no person or lead is named |
| /sounds*, /mobile-app*, /public/app-info, /app*, /privacy, /data-deletion, /healthz, /cron/tick | N | |
| /call-delete-access*, /call-delete/app | N | |

---

## 17. Jobs, webhooks and pushes

| Job | Builder | Change |
|---|---|---|
| checkResponseSla, checkInactiveLeads, sendFollowUpReminders, sendOverdueAlerts, sendMorningSummary, sendVisitReminders, sendFollowUpDrips | SALES | Section 13 |
| sendPaymentReminders | SALES | `partLead(lead, credited person)`; overdue to the credited person |
| runIdleWorkflows, workflows | SALES | 15.5 |
| Meta feedback | SALES | None |
| sendReportTo, runScheduledReports | SALES | `buildReport` with the view |
| upgradeScoringOnce, keepExistingHotOnce, rescoreAll | SALES | `rescore` handles parts; both start-up updates skip shared leads |
| syncMetaLeads, pullMetaLead, website, portal, google-ads webhooks | SALES (metaLeads.ts), CHAT_AI (webhooks.ts) | Through `ingestLead`. The welcome message goes once, from the main person's view |
| WhatsApp webhook, processQueue, launchScheduledCampaigns | CHAT_AI | 15.4. "Campaign message sent" `{ for: main person }` |
| finishCall (telephony) | CALLS | `markResponded(lead, call.user_id)`, `rescore(lead, { userId })` |
| ingestCalls, rematchUnmatched, missed-call task | CALLS | `addTimeline` calls `markResponded(lead, c.user_id)`. Callback task: 10; the "already returned" and "task exists" checks look at that person only |
| callAiTick | CALLS | 15.8; managers above the recording's person |
| callListTick, refill, redistributeIdle, giveRows | CALLS | Skip shared leads. `noteEnquiry` `{ for: 'everyone' }` |
| purgeOldRecordings, purgeOldTrash, checkOfflinePhones, scanActivity, backup, marketingTick, sweepAiActions, aiJobsTick, pruneAiAudit | none | No lead shown to a caller |
| Phone push (`pushToUser`), staff WhatsApp | none | They carry what `notify` was given |

---

## 18. AI tools (assistant and Claude connector) (CHAT_AI)

| Tool | Member gets | Change |
|---|---|---|
| search_leads, get_hot_leads | V W | `leadRows` on the view, `leadFilters(..., { viewer })`, `next_follow_up` own |
| get_lead_details | V W | Names from the view (`owner` is themself, no pre-sales), tasks and visits own |
| get_lead_history | W | `workSql(activities)`, `personSql` |
| get_followups, get_site_visits, get_bookings | V W | Section 16 rules; host by `personSql` |
| list_call_lists, report_summary | V T | View |
| get_team_performance, get_my_targets | T | Section 14 |
| list_projects, list_staff | N | |
| crm_daily_update, telecaller_scorecard, speed_to_lead, paid_leads_not_called, campaign_results, campaign_cost, funnel, lost_reasons, period_compare, inventory_vs_demand | V W T | `Scope` in `analysis/common.ts` gains `from`; every `leads l` becomes `${scope.from} l`. `FIRST_CALL_SQL`, visits, bookings and `worked` add `workSql`. Per-person rows follow section 14 |
| duplicates_overview | V | `leadFlags` with the viewer. `called_by_several_people` counts visible people only |
| create_followup, update_lead_temperature, update_lead_stage | P | Through `leadWrites` |
| assign_leads | P | 8.5. For an admin on a shared lead: "Open the lead to change its people." |
| distribute_unassigned, distribute_call_list_batch | N | Never touch a shared lead |
| message_staff | V | The lead link is kept only when `viewLead` works for every receiver. The sender is told "link left out" exactly as today |
| send_my_report, send_report | V T | Report of the receiver's own view |

---

## 19. Files and owners

- **CORE:** server/db.ts, migrations.ts, seed.ts, auth.ts, app.ts, services/core.ts, leads.ts, leadWrites.ts, routing.ts, filters.ts, **sharedLeads.ts (new)**, protection.ts, hierarchy.ts, matching.ts, featureGate.ts, routes/crm.ts, routes/routing.ts, shared/*.
- **CALLS:** routes/callMonitor.ts, callSync.ts, callDelete.ts, callAi.ts, dialer.ts, account.ts; services/phoneCalls.ts, recordings.ts, callAi.ts, callTrash.ts, callLists.ts, telephony.ts, leadFlags.ts, leadPresence.ts, duplicates.ts, google.ts.
- **SALES:** routes/sales.ts, postsales.ts, payments.ts, workplace.ts, insights.ts, admin.ts, scoring.ts, growth.ts, partners.ts, erase.ts; services/scheduler.ts, scoring.ts, workflows.ts, performance.ts, targets.ts, reports.ts, management.ts, metaFeedback.ts, metaLeads.ts, insight.ts, inventory.ts, workplace.ts, watch.ts, exportFile.ts.
- **CHAT_AI:** routes/messaging.ts, control.ts, aiExec.ts, aiAudit.ts, webhooks.ts, marketing.ts; services/whatsapp.ts, conversations.ts, bot.ts, ai.ts, aiExec/*, analysis/*, alerts.ts, push.ts, fcm.ts, staffMessages.ts, sounds.ts, marketing/*; mcp/*.
- **WEB:** web/src/*. **APP:** mobile/native/*.
- **Nobody:** routes/sounds.ts, legal.ts, mobileApp.ts, config.ts, index.ts, the other small services. No change expected. Ask CORE first.
- Tests: each builder adds `tests/shared-<area>.test.ts`. CORE owns `tests/helpers/sharedLeads.ts`, `tests/shared-guard.test.ts` and `tests/shared-twin.test.ts`.

`inboxNumberSql` (messaging.ts) and `approvalsShownSql` (sales.ts) are used by other files. They keep their signatures. `inboxNumberSql` works on a view with no change.

---

## 20. Web and app

**For callers nothing changes on screen.** No new badge, page, filter or wording. The server's answers do the work, so app 3.1 stays private without an update.

**WEB (admin)**
- Leads list: a small "Shared, 3 people" chip on shared rows, a "Shared" quick filter (`flag=shared`), and in the bulk bar "Share with" beside "Assign".
- Share window: "All on duty" or "Choose people"; search; each chosen person with a project picker (default filled in) and one "Main" mark; a counter "3 of 5"; one line: "Callers will not see each other."
- Lead page, admin: a "People" tab with one card per person, "Everyone" and a tap on a card to filter; one timeline (`/work` mixed by time with `/calls`), names on every row, playable recordings; Add person, Change project, Make main, Close, Open again, Remove; "Stop everyone" as its own red button with a confirm window, and "Undo stop". Controls that change a stage, tag or note on a shared lead first ask "Whose part?".
- Managers with people under them on the lead: the same cards, read only, with no line about others.
- Settings, Features: one admin card for the switch, the most people per lead, minutes between callers and calls per day.
- Lead Routing: "Give to one person in turn", "Least busy", "Everyone chosen", "All on duty", with a project per person.
- Show all of this from admin-only fields (`user.role === 'admin'` and the fields in the answer), never by guessing. Load it as a separate chunk.

**APP (admin)**: the People cards and combined timeline with player on the lead page; Share with several people from the lead and from a multi-select on the list; Stop everyone. Read `can_play` per recording when present, else `can.listen`. Unknown JSON fields are already ignored. The caller card and any offline copy keep only what `/api/leads` returned.

---

## 21. Tests

1. **Guard (CORE).** Reads the server source: `leadScope(`, `visibleLead(` and `workableLead(` may appear only in core.ts and in an allow list that must be empty before release. Every column of `leads` is in one list of section 4. `UPDATE lead_members` appears only in sharedLeads.ts.
2. **Twin (CORE), the most important one.** Two customers, set up the same for caller B: one shared with A and C, one B's alone. A and C then do everything: calls, results, notes, stages, tags, heat, visits, bookings requests, documents, other numbers, WhatsApp, do not contact, wrong number, recordings, KYC. After each step, every GET that B can reach is read before and after and must be equal, apart from clock fields. Also `?owner=<A>`, `task=`, `flag=`, `label=`, `q=` probes, ids of A's tasks, visits, documents, recordings and approvals (same 404 as id 999999), and B's notifications.
3. The same for a closing manager with no team, a sourcing manager, a person with data scope "All leads", a site head of B's project only, and Payment Follow-up.
4. Manager over A sees A and themself, never B. Admin sees all.
5. Do not contact, wrong number, stop everyone, undo, booking, cancel, hand off, move, remove, add again, merge, erase.
6. Off switch: sharing refused, old shared leads still private.
7. Rule modes on and off. Limits: order only, never a refusal.
8. Every existing test passes unchanged.
9. **Hand-off chain** (`tests/shared-handoff.test.ts`). The same steps on a lead with one owner, a shared lead where the telecaller is the main person and one where she is not: handed over, passed on by one or two holders, given back by the holder, her manager or an admin; her own do-not-contact mark; follow-ups finished or moved on either side; a visit, follow-up or note added after the hand-over. The pages of the giver, the holder and her manager must be equal line for line, in the same order, and the pages of a colleague with a part of his own must not change by a word at any step. Also: a stage, tag, call result or correction by either end; a flat on hold, a booking asked for before or after the hand-over, and the sale; what the holder writes about a visit; an admin's give-back that leaves the main person alone.
10. **Last findings** (`tests/shared-final.test.ts`), the same twins: PAN and Aadhaar numbers through a hand-off, a pass-on and a give-back; files uploaded by the owner's manager, the holder's manager and a site head; a booked lead that is passed on, taken by a manager or given back, then paid and cancelled; the first lines of a lead a rule gives to several people; the lines Payment Follow-up reads; a manager taking back a lead their caller handed to someone already on it (the colleague's pages must not change); two hand-overs to one person within one second.

Run one file at a time: `npx tsx --test tests/<file>`. Types: `npx tsc --noEmit`.

---

## 22. Build order

1. CORE first lands sections 2 and 3 (tables, helpers, core.ts, changed signatures with safe defaults). All later work compiles against it. Until a file is converted, shared leads are missing there for callers. That is safe.
2. CALLS, SALES, CHAT_AI, and the rest of CORE in parallel.
3. WEB and APP from section 9, at the same time.
4. Guard and twin tests, then a full pass. The switch stays off until both are green.

---

## 23. Known limits and choices made here

**A sharp caller could still notice these. They follow from the decisions, not from a leak:**
- On a shared lead a caller can play their own recordings without the permission; on other leads they cannot (decisions 9 and 10).
- WhatsApp is "not available for this lead" for everyone but the main person (decision 8).
- The customer may say "someone from your office already called", or answer the main person's chat about a visit another person booked. An automatic visit message has to go out, because it carries the visit code.
- The customer's name or main number may change when someone corrects it. They are shared by all, as the brief says.
- A follow-up set by someone who then passes the lead on, or gives it back, becomes the next person's own (their name on it, in their own list, due for them). On a lead with one owner it keeps the name of who set it, who can no longer open the lead.
- A part marked do not contact by its person cannot be handed off or moved to a third person (422); a lead with one owner can. The giver's own mark on a lead they handed over is not shown to the holder.
- Whoever gets a lead by hand-off reads its stage, visits, follow-ups, files, flats and PAN and Aadhaar numbers, but not the lines from before the hand-over about notes, calls, uploads or "KYC details updated": those stay with who wrote them (8.4). On a lead with one owner the new owner reads the whole history.
- Payment Follow-up reads, of a shared lead, the booking, its flat and the booking's own lines (payment, approval, stage). Files and the other lines of the booked person stay out, so their next action can read "Collect KYC documents" where a lead with one owner says "Check the payment schedule".
- A lead that a rule gives to several people and that a member of staff typed in shows "Assigned by mapping" and "Lead created" without that person's name; a lead for one person names them.
- A waiting lead that `POST /routing/apply` gives to several people has no "Assigned to <name> | Rule: <rule>" line; one it gives to one person has it.
- A file an admin uploads on a shared lead without naming a person is the office's own: no caller reads it. So is one by a manager or site head who reads several people at work and names nobody.
- Someone who handed their lead to a colleague already on it keeps reading that colleague as the owner, also after the colleague's own lead has moved on: nothing of the colleague's deal may change their page.
- Sales credit for a booking stays with who was credited when it was approved, wherever the lead goes inside its chain. On a lead with one owner the count follows the owner.
- Hand-overs made before `handed_apart` existed are told apart by the clock only: two of them to one person within the same second still read as one chain. Very rare, and nothing new is made that way.

**Choices the owner did not state, easy to change:**
- 60 minutes between callers and 3 calls a day per customer.
- "All on duty" means telecallers, not closing managers.
- A booking asked for by a manager who is not on the lead counts for the caller it was asked for.
- After a booking the booked person becomes the main person.
- A caller may undo their own do not contact mark. They cannot undo anyone else's stop.
- A sourcing manager does not see a partner's lead once it is shared, unless they or their team are on it.
- "All leads" in a person's data scope does not open shared work. Only the admin role sees everything.
- Follow-ups on shared leads are not handed over for a day's absence.

**Not changed, by decision 10:** on a lead with one owner, a visit can still move a Booked lead back to a visit stage, anyone working it can remove do not contact, and a new follow-up goes to the owner. On shared leads all three are right.
