# Call module version 2: binding plan

Written 29 November 2026 on branch `crm-ui-upgrade`. Source of requirements: `docs/CALL-MODULE-BRIEF.md`.
This file is the contract for the parallel build. Names, paths, JSON fields and file owners here are final. If something must change, change this file first and tell the other engineers. Section 12 lists where the server, as built, differs from the sections before it. Section 13 does the same for the AI part. Section 15 lists what the security, Android and web reviews and the final pass changed in the contract; where it differs from an earlier section, section 15 is right. Section 14 does the same for the web screens and the phone app, and lists what the review found. The requirement-by-requirement status, the API list and the deployment steps are in `docs/CALL-MODULE-STATUS.md`.

What was verified while writing this plan (nothing else was run):

| Check | Result |
| --- | --- |
| `npx tsx --test tests/call-recordings.test.ts` (baseline before any change) | 6 tests, 6 pass, 0 fail |
| Installed `@anthropic-ai/sdk` version | 1.12.0 |
| Claude audio input, from the installed SDK types (`resources/messages/messages.d.ts`, `ContentBlockParam`) | No audio block. Inputs are text, image (`image/jpeg, png, gif, webp`), document (`application/pdf`, `text/plain`), search result, tool blocks. |
| Claude audio input, from the official features page (`platform.claude.com/docs/en/build-with-claude/overview`, fetched today) | Lists "Vision (images)" and "PDF support". No audio or speech input feature. |
| Gemini audio input, from Google's audio page (`ai.google.dev/gemini-api/docs/audio`, fetched today) | Audio input is supported: wav, mp3, mpeg, aiff, aac, ogg, flac, m4a, opus, webm and others. 20 MB total request limit for inline data, Files API above that, up to 9.5 hours per prompt, 32 tokens per second of audio. Hindi and Marathi are not named on that page. AMR is not in the list. |

Not verified here: any real phone, any real AI key, the Gemini REST upload path for files over 20 MB (the page fetched shows SDK examples only; engineer B must confirm it before using it).

---

## 1. Audit (short)

| Area | What exists today | File |
| --- | --- | --- |
| Stack | Express 5 + TypeScript run by `tsx`, `node:sqlite` (WAL, foreign keys ON), React 19 + react-router 7 + Vite + Tailwind 4, zod 4. Node 22 in Docker, 26 on this laptop. | `package.json`, `Dockerfile` |
| Database | One SQLite file. Tables are created with `CREATE TABLE IF NOT EXISTS`, new columns with `addColumn()`. Timestamps are UTC text `YYYY-MM-DD HH:MM:SS`. | `server/db.ts` |
| Sign-in | Cookie session (`sessions`), scrypt passwords, lockout after 5 tries, two-factor for admins. Phone app: bearer device token, only its SHA-256 stored, 90 days rolling. | `server/auth.ts`, `server/routes/callSync.ts` |
| Employees | `users` (role, status, `manager_id`, `team` text, `data_scope`). Team tree: `teamOf()`, `managerChain()`. | `server/services/hierarchy.ts` |
| Permissions | `PERMISSION_GROUPS` in `shared/domain.ts`; role sets in setting `role_permissions`; per-person in `user_permissions`. Admin always has all. New ones are rolled out through `ADDED_ACTIONS`. | `shared/domain.ts`, `server/migrations.ts`, `server/routes/control.ts` |
| Leads | `leads`, one phone each: `leads.phone TEXT NOT NULL UNIQUE`, stored as `+91XXXXXXXXXX` by `normalizePhone()`. Visibility: `leadScope()`, `visibleLead()`, `workableLead()`. Soft delete `deleted_at`. | `server/services/core.ts` |
| Projects and teams | `projects`, `user_projects`; team is `users.team` plus the manager tree. | `server/db.ts` |
| Calls | `calls` = one row per tap on a lead's Call button (provider id `phone-...`) or Exotel call. `activities` type `call` = the saved call result; Performance and Calling mode count these. | `server/routes/dialer.ts`, `crm.ts`, `performance.ts` |
| Call sync v1 | `call_devices`, `call_recordings` (`lead_id NOT NULL`), encrypted files in `<data>/recordings/YYYY-MM/*.bin`, SHA-256 dedupe, retention setting `recording_retention_days`, play route with range, audit on play and download. Only outgoing calls started from the Call button are accepted. | `server/services/recordings.ts`, `server/routes/callSync.ts` |
| AI | Gemini text through `fetch` (`services/ai.ts`). Claude and Gemini with a zod schema through `generate()` (`services/marketing/llm.ts`). Keys: encrypted in setting `connections`, edited in Settings, Connections (`gemini_key`, `gemini_model`, `claude_key`, `claude_model`), copied into `config`. Defaults: `gemini-3.8-flash`, `claude-opus-5-5`. | `server/services/connections.ts`, `server/config.ts` |
| WhatsApp | `wa_messages`, `sendText()` (24-hour window enforced), `sendTemplate()`. Route `POST /api/inbox/:leadId/text`. | `server/services/whatsapp.ts`, `server/routes/messaging.ts` |
| Android apps | `mobile/`: Capacitor wrapper of the website (not touched). `callsync/`: Kotlin, 6 classes, WorkManager every 15 minutes, MediaStore plus a chosen folder, token in Android Keystore, `versionCode 1`, `versionName "1.0"`, signed with the debug key. | `callsync/` |
| Storage | Everything under the data folder (`dirname(DB_PATH)`, `/data` in Docker). `STORAGE_LIMIT_MB` limit. AES-256-GCM with the app key. | `server/services/secrets.ts` |
| Deployment | Coolify on the VPS, `Dockerfile`, `/data` volume. A push does not deploy; the owner presses Redeploy. Daily database copy in `/data/backups`. Recordings are not in the in-app backup download. | `Dockerfile`, `server/services/scheduler.ts` |

Three facts that shape the design:

1. `call_recordings.lead_id` is `NOT NULL` with a foreign key. SQLite cannot relax that without rebuilding the table, and rebuilding is not allowed here. So recordings with no lead yet go into a new table and are moved across when a person links them.
2. Leads have no second phone column. Today the only "other number" a lead can have is the phone of a lead that was merged into it (`leads.merged_into`, the pattern `COALESCE(merged_into, id)` in `whatsapp.ts`). A new table `lead_phones` adds real alternate numbers.
3. Lead merge (`POST /api/leads/merge`) moves every table that has a column named `lead_id`. New tables use that exact column name so merges keep working with no change.

---

## 2. Gap table

Status: Done = works in version 1. Part = some of it exists. Missing = new work. Owner letters are from section 9.

| # | Requirement in the brief | Status | Where it changes | Owner |
| --- | --- | --- | --- | --- |
| 1 | App never records; phone's own dialer records | Done | no change | C |
| 2 | Detect incoming, outgoing, missed, rejected, answered | Part (app reads all, server drops all but CRM outgoing) | `server/services/phoneCalls.ts` (new), `routes/callSync.ts` | A |
| 3 | Sync call logs to the CRM, no duplicates, incremental | Missing | `db.ts` (`phone_calls`), `phoneCalls.ts`, `callsync/SyncWorker.kt` | A, C |
| 4 | Upload recordings securely, checksum, verify, no duplicates | Done for CRM calls | extended in `routes/callSync.ts`, `services/recordings.ts` | A |
| 5 | Match calls to leads by number, employee and device | Missing (only Call-button match) | `phoneCalls.ts` | A |
| 6 | Alternate numbers on leads | Missing | `db.ts` (`lead_phones`), routes, lead page | A, E |
| 7 | Ambiguous and unmatched review queue, link to lead, never auto-create leads | Missing | `phoneCalls.ts`, `routes/callMonitor.ts` (new), `web/src/pages/Calls.tsx` (new) | A, D |
| 8 | Call history on the lead: direction, employee, number, time, duration, status, recording, AI, notes, next follow-up | Part (CRM calls only) | `GET /api/leads/:id/calls`, `CallHistory.tsx` | A, E |
| 9 | Player: play, pause, timeline, speed, download by permission, transcript, summary | Part (native player, speed, download) | `web/src/components/CallPlayer.tsx` (new) | E |
| 10 | Admin overview cards | Missing | `routes/callMonitor.ts`, `Calls.tsx` | A, D |
| 11 | Employee performance table | Missing | same | A, D |
| 12 | Filters: date, employee, team, project, source, type, status, recording | Missing | same | A, D |
| 13 | Recording management: list, search, metadata, flag, link unmatched | Missing | same | A, D |
| 14 | Admin grants who may listen and download | Done on the Permissions screen | plus focused switches `GET/PUT /api/call-access` | A, D |
| 15 | Device login, token, logout | Done | login gets the one-phone rule | A |
| 16 | One phone per employee; revoke, unlink, reassign | Part (switch off only, and a switched-off phone can sign in again) | `routes/callSync.ts`, `db.ts` | A, D |
| 17 | Device status: last seen, battery, last sync, app version, permissions, queue counts | Missing | `POST /api/call-sync/heartbeat`, `call_devices` columns | A, C, D |
| 18 | App dashboard, permissions and setup screen | Part (one screen) | `callsync/` | C |
| 19 | Setup wizard with test call; compatibility detection and report | Missing | `callsync/`, `POST /api/call-sync/compat`, `call_device_reports` | C, A, D |
| 20 | Sync after a call ends, periodically, when internet returns, on Sync now | Part (periodic and Sync now) | `callsync/` (call-log content trigger) | C |
| 21 | Persistent upload queue, backoff, manual retry, clear errors | Part (SharedPreferences sets) | `callsync/QueueDb.kt` (new) | C |
| 22 | Admin upload policy: Wi-Fi only, mobile data, max size, concurrency, upload hours | Missing (Wi-Fi switch on the phone only) | `GET/PUT /api/call-settings`, `GET /api/call-sync/policy` | A, C, E |
| 23 | App deletes nothing from the phone | Done | no change | C |
| 24 | AI provider choice, keys server-side only | Part (keys exist; nothing for calls) | `server/services/callAi.ts` (new) | B |
| 25 | Transcription, summary, qualification, objections, follow-up extraction | Missing | `callAi.ts` | B |
| 26 | Suggested tasks and WhatsApp drafts a person approves | Missing | `routes/callAi.ts`, `CallPlayer.tsx` | B, E |
| 27 | Calls and WhatsApp in one lead timeline | Part (`activities`) | new activity types `phone_call`, `ai_call` | A, B, E |
| 28 | Private storage, encrypted, no public URLs, audited access | Done | parked files use the same code | A |
| 29 | Retention, storage view, max recording size | Part (retention) | `call-settings`, overview `storage` | A, D, E |
| 30 | Lead erase also erases that lead's recordings and transcripts | Missing (gap in version 1) | `crm.ts` erase calls `eraseLeadCalls()` | A |
| 31 | Employees are told the phone is monitored | Missing | policy `monitoring_notice`, app shows it and records the tap | A, C |
| 32 | Internal distribution and update of the Call Sync APK | Missing | `GET/POST /api/call-app` | A, D |
| 33 | No customer announcement bypass | Not built, by decision | advise a privacy-notice line; nothing in code | none |

---

## 3. Database (additive only)

All of this goes in `server/db.ts`, in one new block placed after the existing `call_devices` / `call_recordings` block. Nothing existing is dropped, renamed or rebuilt.

### 3.1 New columns on existing tables

```ts
// calls made from a phone, as the phone itself reported them
addColumn('call_devices', 'android_id', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'phone_uid', `TEXT NOT NULL DEFAULT ''`);        // identity of the physical phone, set once
addColumn('call_devices', 'assigned_at', 'TEXT');                          // when this employee got this phone
addColumn('call_devices', 'released_at', 'TEXT');                          // when they stopped having it
addColumn('call_devices', 'sdk_int', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'app_version_code', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'dialer_package', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'dialer_label', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'battery_percent', 'INTEGER');
addColumn('call_devices', 'charging', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'network', `TEXT NOT NULL DEFAULT ''`);           // wifi | mobile | none | ''
addColumn('call_devices', 'permissions', `TEXT NOT NULL DEFAULT '{}'`);     // JSON, see heartbeat
addColumn('call_devices', 'recording_source', `TEXT NOT NULL DEFAULT ''`);  // mediastore | folder | none | ''
addColumn('call_devices', 'recording_folder', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'queue_calls', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'queue_pending', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'queue_failed', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'last_failures', `TEXT NOT NULL DEFAULT '[]'`);   // JSON, newest 20
addColumn('call_devices', 'last_error', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'free_storage_mb', 'INTEGER');
addColumn('call_devices', 'last_call_sync_at', 'TEXT');
addColumn('call_devices', 'last_call_s', 'INTEGER NOT NULL DEFAULT 0');     // newest call start stored for this phone, epoch seconds
addColumn('call_devices', 'compat_status', `TEXT NOT NULL DEFAULT 'unknown'`); // unknown | compatible | partial | not_compatible
addColumn('call_devices', 'compat_checked_at', 'TEXT');
addColumn('call_devices', 'notice_ack_at', 'TEXT');
addColumn('call_devices', 'policy_version_seen', 'INTEGER NOT NULL DEFAULT 0');

addColumn('call_recordings', 'phone_call_id', 'INTEGER');
addColumn('call_recordings', 'flagged_at', 'TEXT');
addColumn('call_recordings', 'flagged_by', 'INTEGER');
addColumn('call_recordings', 'flag_reason', `TEXT NOT NULL DEFAULT ''`);
```

One backfill, run right after the `addColumn` lines, safe to repeat:

```sql
UPDATE call_devices SET phone_uid = device_key WHERE phone_uid = '';
UPDATE call_devices SET assigned_at = registered_at WHERE assigned_at IS NULL;
```

### 3.2 New tables

```sql
CREATE TABLE IF NOT EXISTS phone_calls (
  id INTEGER PRIMARY KEY,
  device_id INTEGER NOT NULL REFERENCES call_devices(id),
  phone_uid TEXT NOT NULL,
  user_id INTEGER NOT NULL REFERENCES users(id),
  origin TEXT NOT NULL DEFAULT 'log',              -- log | recording
  type TEXT NOT NULL,                              -- outgoing | incoming | missed | rejected | unknown
  answered INTEGER NOT NULL DEFAULT 0,             -- 1 when type is incoming or outgoing and duration > 0
  number TEXT NOT NULL DEFAULT '',                 -- normalised; '' when hidden or unusable
  number_raw TEXT NOT NULL DEFAULT '',             -- as the phone sent it, at most 30 characters
  started_at TEXT NOT NULL,                        -- UTC
  started_s INTEGER NOT NULL,                      -- epoch seconds, part of the duplicate key
  duration_seconds INTEGER NOT NULL DEFAULT 0,
  sim_id TEXT NOT NULL DEFAULT '',
  log_id TEXT NOT NULL DEFAULT '',
  lead_id INTEGER REFERENCES leads(id),
  call_id INTEGER REFERENCES calls(id),            -- the Call-button record, when there is one
  match_status TEXT NOT NULL DEFAULT 'unmatched',  -- matched | ambiguous | unmatched
  match_method TEXT NOT NULL DEFAULT '',           -- crm_call | exact | merged_number | alternate | late | manual | ''
  match_candidates TEXT NOT NULL DEFAULT '[]',     -- JSON array of lead ids, when ambiguous
  contact_kind TEXT NOT NULL DEFAULT '',           -- '' | partner | staff | ignored | hidden
  contact_label TEXT NOT NULL DEFAULT '',
  matched_by INTEGER REFERENCES users(id),
  matched_at TEXT,
  recording_status TEXT NOT NULL DEFAULT 'none',   -- none | pending | uploaded | parked | deleted
  note TEXT NOT NULL DEFAULT '',
  tags TEXT NOT NULL DEFAULT '[]',
  dismissed_at TEXT,
  dismissed_by INTEGER REFERENCES users(id),
  dismiss_reason TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  UNIQUE (phone_uid, started_s, type, number_raw, duration_seconds)
);
CREATE INDEX IF NOT EXISTS idx_phone_calls_time ON phone_calls(started_at);
CREATE INDEX IF NOT EXISTS idx_phone_calls_user ON phone_calls(user_id, started_at);
CREATE INDEX IF NOT EXISTS idx_phone_calls_lead ON phone_calls(lead_id, started_at);
CREATE INDEX IF NOT EXISTS idx_phone_calls_number ON phone_calls(number);
CREATE INDEX IF NOT EXISTS idx_phone_calls_match ON phone_calls(match_status, started_at);
CREATE INDEX IF NOT EXISTS idx_phone_calls_device ON phone_calls(device_id, started_at);
CREATE INDEX IF NOT EXISTS idx_phone_calls_call ON phone_calls(call_id);

CREATE TABLE IF NOT EXISTS lead_phones (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  phone TEXT NOT NULL,                             -- normalised
  label TEXT NOT NULL DEFAULT '',
  source TEXT NOT NULL DEFAULT 'manual',           -- manual | call_link
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  UNIQUE (lead_id, phone)
);
CREATE INDEX IF NOT EXISTS idx_lead_phones_phone ON lead_phones(phone);

CREATE TABLE IF NOT EXISTS call_recordings_parked (
  id INTEGER PRIMARY KEY,
  phone_call_id INTEGER REFERENCES phone_calls(id),
  user_id INTEGER REFERENCES users(id),
  device_id INTEGER REFERENCES call_devices(id),
  purpose TEXT NOT NULL DEFAULT 'review',          -- review | test
  original_filename TEXT NOT NULL DEFAULT '',
  storage_name TEXT NOT NULL UNIQUE,
  mime TEXT NOT NULL,
  size INTEGER NOT NULL,
  duration_seconds INTEGER,
  file_hash TEXT NOT NULL UNIQUE,
  recorded_at TEXT,
  simulated INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_parked_call ON call_recordings_parked(phone_call_id);

CREATE TABLE IF NOT EXISTS call_ignored_numbers (
  phone TEXT PRIMARY KEY,                          -- normalised
  note TEXT NOT NULL DEFAULT '',
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);

CREATE TABLE IF NOT EXISTS call_device_reports (
  id INTEGER PRIMARY KEY,
  device_id INTEGER NOT NULL REFERENCES call_devices(id),
  user_id INTEGER REFERENCES users(id),
  manufacturer TEXT NOT NULL DEFAULT '',
  model TEXT NOT NULL DEFAULT '',
  android_version TEXT NOT NULL DEFAULT '',
  sdk_int INTEGER NOT NULL DEFAULT 0,
  app_version TEXT NOT NULL DEFAULT '',
  dialer_package TEXT NOT NULL DEFAULT '',
  dialer_label TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL,                            -- the server's verdict: compatible | partial | not_compatible
  claimed_status TEXT NOT NULL DEFAULT '',         -- what the phone said
  recording_source TEXT NOT NULL DEFAULT '',
  recording_folder TEXT NOT NULL DEFAULT '',
  recording_format TEXT NOT NULL DEFAULT '',
  detection_delay_seconds INTEGER,
  upload_result TEXT NOT NULL DEFAULT '',          -- ok | failed | skipped
  test_parked_id INTEGER,
  checks TEXT NOT NULL DEFAULT '[]',               -- JSON [{key, ok, detail}]
  scenarios TEXT NOT NULL DEFAULT '{}',            -- JSON {scenario_key: {result, note}}
  notes TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_device_reports ON call_device_reports(device_id, id);

-- AI results. Created by A in db.ts; read and written by B's code. One row per recording.
CREATE TABLE IF NOT EXISTS call_ai (
  id INTEGER PRIMARY KEY,
  recording_id INTEGER NOT NULL UNIQUE REFERENCES call_recordings(id) ON DELETE CASCADE,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  phone_call_id INTEGER,
  status TEXT NOT NULL DEFAULT 'queued',           -- queued | transcribing | analysing | done | failed | skipped
  step TEXT NOT NULL DEFAULT 'full',               -- full | transcript_only
  error TEXT NOT NULL DEFAULT '',
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at TEXT,
  requested_by INTEGER REFERENCES users(id),       -- NULL when started automatically
  audio_seconds INTEGER NOT NULL DEFAULT 0,
  transcript TEXT NOT NULL DEFAULT '',             -- JSON, see 6.3
  transcript_language TEXT NOT NULL DEFAULT '',
  analysis TEXT NOT NULL DEFAULT '',               -- JSON, see 6.4
  summary TEXT NOT NULL DEFAULT '',
  qualification TEXT NOT NULL DEFAULT '',
  interest_level TEXT NOT NULL DEFAULT '',
  objections TEXT NOT NULL DEFAULT '[]',           -- JSON array of objection type strings
  transcribe_provider TEXT NOT NULL DEFAULT '',
  transcribe_model TEXT NOT NULL DEFAULT '',
  analyse_provider TEXT NOT NULL DEFAULT '',
  analyse_model TEXT NOT NULL DEFAULT '',
  simulated INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now')),
  completed_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_call_ai_lead ON call_ai(lead_id);
CREATE INDEX IF NOT EXISTS idx_call_ai_status ON call_ai(status, next_attempt_at);

CREATE TABLE IF NOT EXISTS call_ai_suggestions (
  id INTEGER PRIMARY KEY,
  call_ai_id INTEGER NOT NULL REFERENCES call_ai(id) ON DELETE CASCADE,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  kind TEXT NOT NULL,                              -- task | whatsapp
  payload TEXT NOT NULL,                           -- JSON, see 5.4
  status TEXT NOT NULL DEFAULT 'suggested',        -- suggested | approved | dismissed
  result_id INTEGER,                               -- tasks.id or wa_messages.id once approved
  decided_by INTEGER REFERENCES users(id),
  decided_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_call_ai_sugg ON call_ai_suggestions(call_ai_id);
CREATE INDEX IF NOT EXISTS idx_call_ai_sugg_lead ON call_ai_suggestions(lead_id, status);
```

### 3.3 Settings keys (table `settings`)

| Key | Shape | Default | Owner |
| --- | --- | --- | --- |
| `call_sync_policy` | `{scope, upload_network, max_upload_mb, concurrent_uploads, upload_hours, sync_interval_minutes, lookback_days, min_app_version_code}` | `{scope:'crm_only', upload_network:'any', max_upload_mb:60, concurrent_uploads:1, upload_hours:null, sync_interval_minutes:15, lookback_days:7, min_app_version_code:0}` | A |
| `call_sync_policy_version` | integer, plus 1 on every save | 1 | A |
| `call_offline_minutes` | integer | 60 | A |
| `recording_retention_days` | integer, existing | 0 | A |
| `call_app` | `{version_name, version_code, size, sha256, uploaded_at, uploaded_by} \| null` | null | A |
| `call_ai` | see 6.6 | see 6.6 | B |

### 3.4 Duplicate protection

| Thing | Rule |
| --- | --- |
| Phone call rows | `UNIQUE (phone_uid, started_s, type, number_raw, duration_seconds)`. `started_s` is the call's start in whole seconds, so version 1 phones (second precision) and version 2 phones (millisecond precision) make the same key. Insert with `INSERT ... ON CONFLICT DO NOTHING`. |
| The physical phone | `call_devices.phone_uid`. Set once when the row is created: reuse the `phone_uid` of an existing row with the same non-empty `android_id`, else of a row with the same `device_key`, else `android_id`, else `device_key`. It never changes afterwards. A phone that is reinstalled or handed to another employee keeps the same `phone_uid`, so re-sent calls are not stored twice. |
| Recording files | SHA-256 `file_hash`, unique in `call_recordings` and in `call_recordings_parked`. Both are checked inside one transaction before a file is stored. |
| Alternate numbers | `UNIQUE (lead_id, phone)`. The same number may sit on two leads; that is what makes a call ambiguous. |

### 3.5 Soft delete and retention

| Item | Rule |
| --- | --- |
| Phone calls | Never hard-deleted by people. "Not a customer" sets `dismissed_at`, `dismissed_by`, `dismiss_reason`. Restore clears them. |
| Recordings on leads | Existing behaviour stays: admin delete and nightly retention remove the file and the row; `phone_calls.recording_status` becomes `deleted`; `call_ai` rows go with the recording (cascade). The AI summary stays readable on the lead as an `ai_call` activity. |
| Parked recordings | Same retention days as filed ones. `purpose = 'test'` rows are removed after 7 days. |
| Lead erase | New `eraseLeadCalls(leadId)`: deletes that lead's recordings and files, AI rows, `lead_phones` rows; sets `number = ''`, `number_raw = 'erased'`, `note = ''`, `tags = '[]'` on its `phone_calls`. Called inside the existing erase transaction in `crm.ts`. |
| Backups | Recordings stay out of the in-app backup download. Use Coolify's volume backup, or a nightly copy of `/data/recordings`. Take a database backup before deploying this version. |

---

## 4. Matching engine

Lives in `server/services/phoneCalls.ts` (owner A). Exported: `normaliseCallNumber`, `matchNumber`, `ingestCalls`, `linkCall`, `unlinkCall`, `dismissCall`, `rematchUnmatched`, `resolveCallForRecording`, `callScope`.

### 4.1 Number normalisation: `normaliseCallNumber(raw): { number: string, usable: boolean }`

Applied in this order. The first rule that fits wins.

| # | Input after removing everything except digits and a leading `+` | Result |
| --- | --- | --- |
| 1 | empty, or fewer than 7 digits, or Android's hidden values (`-1`, `-2`, `-3`) | `number = ''`, not usable, `contact_kind = 'hidden'` |
| 2 | starts with `00` | replace `00` with `+`, continue |
| 3 | `+910` followed by 10 digits | drop that `0`, continue |
| 4 | 10 digits starting 6 to 9 | `+91` + digits |
| 5 | `0` + 10 digits starting 6 to 9 | `+91` + the 10 digits |
| 6 | `91` + 10 digits starting 6 to 9 | `+` + digits |
| 7 | `0` + 10 digits starting 1 to 5 (landline with STD code) | `+91` + the 10 digits |
| 8 | starts with `+` and has 8 to 15 digits | kept as is |
| 9 | anything else (for example an 8-digit local landline) | `number` = the digits, not usable for matching |

Rules 4, 5, 6 and 8 are the existing `normalizePhone()`; call it for those and do not copy its code. Rules 1, 2, 3, 7 and 9 are new and live only in `phoneCalls.ts`. `normalizePhone()` itself is not changed.

### 4.2 Statuses

| `match_status` | Meaning | Lead attached |
| --- | --- | --- |
| `matched` | exactly one lead | yes |
| `ambiguous` | two or more leads at the same priority level; ids kept in `match_candidates` | no, until a person chooses |
| `unmatched` | no lead | no |

`contact_kind` is a hint on unmatched rows only: `partner` (number equals a `partners.phone` after normalising, label = partner name), `staff` (equals a `users.phone`, label = name), `ignored` (in `call_ignored_numbers`), `hidden` (no number). Rows with a `contact_kind` are left out of the review queue unless a filter asks for them.

### 4.3 Algorithm: `matchNumber(userId, type, startedAtIso, number)`

Run in order. The first level that finds at least one lead decides.

| Level | Rule | Result |
| --- | --- | --- |
| 0 | Only for `type = 'outgoing'`: the existing `matchPhoneCall(userId, startedAt, number)`: a `calls` row by this employee created between 10 minutes before and 3 minutes after the call start, lead not deleted, and when a number is known it equals `leads.phone` or one of that lead's `lead_phones.phone`. | `matched`, `match_method = 'crm_call'`, `call_id` set, `applyCallLog()` called |
| 1 | `leads.phone = number AND deleted_at IS NULL AND merged_into IS NULL` | `matched`, `exact` |
| 1b | `leads.phone = number AND merged_into IS NOT NULL` and the lead it was merged into is not deleted | `matched` to the lead it was merged into, `merged_number` |
| 2 | `lead_phones.phone = number` joined to leads that are not deleted | one lead: `matched`, `alternate`; more than one: `ambiguous` |
| 3 | Existing customers: buyers are rows in `leads`, so levels 1 and 2 already cover them. Other known contacts (`partners.phone`, `users.phone`) are not leads: the call stays `unmatched` with `contact_kind` set. | hint only |
| 4 | Configured rule: number is in `call_ignored_numbers` | `unmatched`, `contact_kind = 'ignored'`; its recordings are refused at check time and never leave the phone |
| none | | `unmatched` |

Rules that keep version 1 on top:

- Level 0 always runs first and is the only level used when policy `scope = 'crm_only'`. In that scope a call that fails level 0 is not stored at all, exactly as today.
- The one change to `matchPhoneCall()` is accepting the lead's alternate numbers as well as `leads.phone`. Its signature and return value stay the same.
- One `calls` row links to one phone call. If two phone calls fall in the same window (a redial), both are matched to the lead with `crm_call`, but `call_id` and `applyCallLog()` go to the one with the longer duration.
- Leads that are soft-deleted or erased (`phone = 'erased-<id>'`) never match.

### 4.4 Later matches

`rematchUnmatched()` runs from the scheduler at most once every 10 minutes: unmatched, not dismissed calls from the last 30 days whose `number` now equals a lead's phone or alternate number are matched with `match_method = 'late'`, and their parked recordings are filed. This covers leads created after the call, with no change to `leads.ts`.

### 4.5 Manual linking

`linkCall(user, phoneCallId, leadId, remember)`:

1. Needs permission `recording.manage`. The call's employee must be inside `callScope(user)`. The lead must pass `visibleLead(user, leadId)`. The lead id is never trusted beyond that check.
2. In one transaction: set `lead_id`, `match_status = 'matched'`, `match_method = 'manual'`, `matched_by`, `matched_at`, clear `match_candidates`; move every parked recording of the call into `call_recordings` (same `storage_name` and `file_hash`, the file is not rewritten) and set `recording_status = 'uploaded'`; add a `phone_call` activity on the lead.
3. If `remember` is true and the number is usable and is not the lead's own phone: insert into `lead_phones` with `source = 'call_link'`, then match every other unmatched call with that number the same way.
4. `audit(req, 'call.link', 'phone_call', id, 'lead <id>; was <old status or old lead>; remembered <yes|no>; <n> more calls')`.

`unlinkCall`: sets the call back to `unmatched`, moves its recordings back to the parked table, deletes their `call_ai` rows, audits `call.unlink`. `dismissCall`: sets the dismissed fields, optionally adds the number to `call_ignored_numbers`, optionally deletes the parked recording, audits `call.dismiss`. A lead is never created by any of this. "Create lead" in the queue opens the existing lead form with the number filled in; after the normal `POST /api/leads` the page calls the link endpoint.

### 4.6 Who a call belongs to

The employee is never taken from the request. It is the employee of the `call_devices` row with this `phone_uid` whose `assigned_at <= started_at` and (`released_at` is null or `released_at > started_at`). If none fits, it is the employee of the token. This keeps calls made before a hand-over with the person who made them.

### 4.7 Tying a recording to a call: `resolveCallForRecording(device, meta)`

1. `meta.call` present: find the row by the duplicate key.
2. Else the nearest answered call of this `phone_uid` whose start is within 180 seconds of the recording's start, and whose number equals `meta.number` when one was sent.
3. Else, in scope `crm_only`: the version 1 path, `matchPhoneCall()`.
4. Else, in scope `all`: create a row with `origin = 'recording'`, `type = 'unknown'`, then run 4.3 on its number. When a real call-log row later arrives for the same phone within 180 seconds and its number equals the row's number or the row has none, that row is updated in place instead of adding a second one.

### 4.8 Timeline activity

For a call that is `matched` and has no `call_id`, add one row to `activities` with `type = 'phone_call'` and a title such as `Incoming call, 3m 12s`, `Missed call`, `Outgoing call, not answered`. Never type `call`: that type means "a saved call result" and is what Performance, Calling mode and lead scoring count. Answered calls use `logActivity()` (updates last activity) and `markResponded()`. Missed, rejected and unanswered calls insert the row directly so they do not reset the quiet-lead clock.

---

## 5. API contract

Conventions for every endpoint:

- Errors are `{ "error": "<plain English sentence>" }` with the HTTP status shown.
- Times in responses are UTC text `YYYY-MM-DD HH:MM:SS` or `null`. Phones send epoch milliseconds in fields ending `_ms`.
- Lists: query `page` (from 1) and `page_size` (default 50, most 200). Response has `rows`, `total`, `page`, `page_size`.
- Phone numbers in web responses go through `maskPhone()` when `phoneMasked(user)` is true; such rows carry `number_masked: true`.
- `callScope(user)`: all employees for an admin or a person whose effective lead scope is `all`; otherwise the person and `teamOf(person)`.
- Shared filter query (`F`) on the monitor endpoints: `from`, `to` (UTC ISO; default is today in India time), `employee` (user id), `team` (`users.team`), `project` (project id), `source` (lead source), `type` (`incoming|outgoing|missed|rejected`), `status` (`answered|not_answered`), `recording` (`with|without|parked|flagged`), `match` (`matched|ambiguous|unmatched`), `device` (device id), `q` (number, lead name or employee name). `project` and `source` keep matched calls only.
- Every device request may carry `v: 2`. Without it the server answers exactly as version 1 does today.

### 5.1 Phone app endpoints (prefix `/api/call-sync`, owner A)

Auth for all but login: header `Authorization: Bearer <device token>`. The token must belong to a `call_devices` row with `status = 'active'`, not expired, whose user is active. The server sets `last_seen_at` on every authenticated request (at most once a minute). Common errors: 401 `Please sign in.` or `This phone is signed out. Please sign in again.`; 429 `Too many requests. Please wait a minute.`

#### POST `/login`

Request:

```json
{
  "email": "string", "password": "string", "code": "string?", "v": 2,
  "device": {
    "key": "string 8-80", "android_id": "string? <=64", "name": "string", "manufacturer": "string", "model": "string",
    "android_version": "string", "sdk_int": 0, "app_version": "string", "app_version_code": 0,
    "dialer_package": "string?", "dialer_label": "string?"
  }
}
```

Responses:

| Status | Body |
| --- | --- |
| 200 | `{ "needs_code": true }` when the account has two-factor and no code was sent |
| 200 | `{ "token": "string", "user": {"id":0,"name":"","role":""}, "expires_days": 90, "device": {"id":0,"name":"","status":"active","compat_status":"unknown"}, "policy": Policy, "notice": "string" }` (`device`, `policy`, `notice` only with `v: 2`) |
| 401 | `Incorrect email or password.` or `That code is not correct.` |
| 403 | `Set a new password on the CRM website first, then sign in here.` / `Set up two-factor login on the CRM website first.` / `This phone was switched off by an admin. Ask them to allow it again.` (a row for this `phone_uid` has `status = 'disabled'`) |
| 409 | `This phone is assigned to <name>. Ask an admin to unlink it first.` (an `active` row for this `phone_uid` belongs to another employee) |
| 429 | `Too many attempts. Try again in 15 minutes.` |

On success the row for `(user_id, device_key)` is inserted or updated, `status = 'active'`, `assigned_at = now`, `released_at = NULL`. Audit `callsync.login`.

`Policy`:

```json
{
  "version": 1, "scope": "crm_only|all", "upload_network": "wifi_only|any", "max_upload_mb": 60,
  "concurrent_uploads": 1, "upload_hours": null, "sync_interval_minutes": 15, "lookback_days": 7,
  "min_app_version_code": 0
}
```

`upload_hours` is `null` or `{ "start": 0-23, "end": 1-24 }` in India time.

#### GET `/status`

200:

```json
{
  "user": {"id":0,"name":"","role":""},
  "device": {"id":0,"name":"","manufacturer":"","model":"","registered_at":"","last_upload_at":null,"status":"active","compat_status":"unknown","last_call_sync_at":null},
  "uploaded_today": 0, "uploaded_total": 0,
  "calls_today": 0, "last_call_ms": 0, "policy_version": 1
}
```

The first four keys are version 1 and keep their meaning. `last_call_ms` is the start of the newest call the server holds for this phone, so a reinstalled app knows where to resume.

#### POST `/logout`

200 `{ "ok": true }`. Sets `status = 'signed_out'`, `released_at = now`.

#### POST `/heartbeat`

Request (all fields optional except `v`):

```json
{
  "v": 2, "trigger": "periodic|call_end|manual|boot|connectivity|wizard",
  "app_version": "2.0", "app_version_code": 2, "android_version": "15", "sdk_int": 35,
  "battery_percent": 0, "charging": false, "network": "wifi|mobile|none",
  "dialer_package": "", "dialer_label": "",
  "permissions": {"call_log": true, "audio": true, "notifications": true, "battery_unrestricted": false, "folder": false},
  "recording_source": "mediastore|folder|none", "recording_folder": "",
  "queue": {"calls": 0, "pending": 0, "failed": 0},
  "failures": [{"filename": "", "error": "", "attempts": 0, "sha256": "string?", "call_started_ms": 0}],
  "free_storage_mb": 0, "last_error": "", "last_call_sync_ms": 0, "last_recording_sync_ms": 0,
  "notice_ack": true
}
```

`failures`: at most 20, strings cut to 200 characters. `queue.calls` is how many call-log rows the phone has read but not yet had accepted.

200:

```json
{
  "ok": true, "server_time_ms": 0,
  "user": {"id":0,"name":""},
  "device": {"id":0,"status":"active","compat_status":"unknown"},
  "policy": Policy, "notice": "string",
  "today": {"calls_synced": 0, "recordings_uploaded": 0},
  "app": {"latest_version_code": 0, "latest_version_name": "", "update_required": false}
}
```

`notice` is the monitoring notice the app must show. `update_required` is true when the app's version code is below `min_app_version_code`.

#### GET `/policy`

200 `{ "policy": Policy, "notice": "string" }`.

#### POST `/calls`

Request:

```json
{
  "v": 2, "trigger": "string?",
  "calls": [
    {"started_ms": 0, "type": "outgoing|incoming|missed|rejected", "duration_seconds": 0, "number": "string|null", "log_id": "string?", "sim_id": "string?"}
  ]
}
```

At most 500 calls per request. A version 1 item (`started_at` ISO text instead of `started_ms`) is still accepted. `number` is cut to 30 characters; `sim_id` to 16.

| Status | Body |
| --- | --- |
| 200 with `v: 2` | `{ "received": 0, "stored": 0, "duplicates": 0, "matched": 0, "ambiguous": 0, "unmatched": 0, "ignored": 0, "last_call_ms": 0, "policy_version": 1 }` |
| 200 without `v` | `{ "received": 0, "matched": 0 }` exactly as today |
| 400 | `The call time is not valid.` or a zod message |

Idempotent: sending the same rows again only raises `duplicates`. In scope `crm_only`, rows that fail level 0 are counted in `ignored` and nothing about them is stored.

#### POST `/recordings/check`

Request:

```json
{
  "v": 2, "sha256": "64 hex", "size": 0, "started_ms": 0, "duration_seconds": 0,
  "number": "string?", "filename": "string?", "mime": "string?", "test": false,
  "call": {"started_ms": 0, "type": "outgoing|incoming", "number": "string|null", "duration_seconds": 0}
}
```

`call` is the call-log row the phone paired the file with, when it found one. Version 1 bodies (`sha256`, `started_at`, `number`) still work.

200:

```json
{ "status": "wanted|duplicate|not_needed|too_large|storage_full", "reason": "string", "upload_id": "<the sha256>", "match_status": "matched|ambiguous|unmatched|null", "phone_call_id": 0 }
```

| `status` | When | What the app does |
| --- | --- | --- |
| `duplicate` | the hash is already stored (filed or parked) | mark done |
| `wanted` | scope `all` and the number is not ignored and the call is not dismissed; or scope `crm_only` and level 0 matched; or `test` is true | upload |
| `not_needed` | scope `crm_only` with no Call-button match; ignored number; dismissed call | mark done, keep the file on the phone |
| `too_large` | `size` over `max_upload_mb` | mark failed for good, show the reason |
| `storage_full` | the server's storage limit would be passed | keep in the queue, try later |

A `wanted` answer sets the call's `recording_status` to `pending`. Unmatched and ambiguous calls answer `wanted` in scope `all`: the file is accepted and parked.

#### POST `/recordings`

Body: the raw file bytes, any `Content-Type`. Query (all strings): `sha256` (required), `started_at` (ISO) or `started_ms` (one required), `duration_seconds`, `number`, `filename`, `call_started_ms`, `call_type`, `call_number`, `call_duration`, `test` (`1`), `v` (`2`).

| Status | Body or message |
| --- | --- |
| 201 | `{ "id": 0, "duplicate": false, "parked": false, "verified": true, "sha256": "", "size": 0, "match_status": "matched", "phone_call_id": 0 }` |
| 200 | same with `"duplicate": true` when the hash was already stored |
| 400 | `The recording file is empty.` / `The file did not arrive complete. It will be sent again.` (hash of the bytes differs from `sha256`) |
| 413 | `This recording is too large.` |
| 415 | `This file is not a recognised audio recording.` |
| 422 | `This recording does not belong to a call made from the CRM.` (scope `crm_only`, no match, not a test) / `This number is on the ignore list.` |
| 507 | `Storage is full. Ask an admin to free space or shorten how long recordings are kept.` |

`id` is a `call_recordings.id` when `parked` is false and a `call_recordings_parked.id` when it is true. `verified: true` means the server hashed the bytes it stored and they equal `sha256`; the app marks a file done only on 200 or 201 with `verified: true`. A matched call files the recording on the lead (`saveRecording`, with `phone_call_id`); an unmatched or ambiguous call parks it. With `test=1` it is parked with `purpose = 'test'` and never appears in the review queue. If a normal upload later arrives with the hash of a test row, that row is promoted instead of storing the file twice.

#### GET `/recordings/test-status?sha256=<64 hex>`

200 `{ "received": true, "id": 0, "size": 0, "mime": "audio/mp4", "duration_seconds": 0, "received_at": "" }` or `{ "received": false }`. Only rows uploaded by this device.

#### POST `/compat`

Request:

```json
{
  "v": 2, "claimed_status": "compatible|partial|not_compatible",
  "manufacturer": "", "model": "", "android_version": "", "sdk_int": 0, "app_version": "",
  "dialer_package": "", "dialer_label": "",
  "recording_source": "mediastore|folder|none", "recording_folder": "", "recording_format": "",
  "detection_delay_seconds": 0, "upload_result": "ok|failed|skipped", "test_sha256": "64 hex?",
  "checks": [{"key": "call_log_permission|audio_permission|notifications|battery|dialer_known|auto_record_confirmed|test_call_seen|recording_found|recording_uploaded|server_confirmed", "ok": true, "detail": ""}],
  "notes": ""
}
```

200 `{ "id": 0, "status": "compatible|partial|not_compatible", "reasons": ["string"] }`.

The server decides the status and does not trust `claimed_status`:

| Server verdict | Rule |
| --- | --- |
| `compatible` | a parked or filed recording with hash `test_sha256` exists, was uploaded by this device in the last 60 minutes, and this phone has at least one stored call in the last 60 minutes or the `call_log_permission` check is ok |
| `partial` | calls reach the server from this phone but no test recording did |
| `not_compatible` | neither |

Stores a `call_device_reports` row and updates `call_devices.compat_status`, `compat_checked_at`.

#### GET `/app-info`

200 `{ "latest_version_code": 0, "latest_version_name": "", "download_path": "/api/call-app/download", "size": 0, "sha256": "" }`; all zero or empty when no app file was uploaded.

### 5.2 Lead page endpoints (prefix `/api`, cookie session, owner A)

#### GET `/leads/:id/calls`

Permission: the lead must pass `visibleLead`. Query: `direction` (`incoming|outgoing`), `status`, `recording` (`with|without`), `page`, `page_size`.

200:

```json
{
  "rows": [CallItem], "total": 0, "page": 1, "page_size": 50,
  "next_follow_up": {"id": 0, "type": "", "due_at": ""},
  "counts": {"total": 0, "incoming": 0, "outgoing": 0, "missed": 0, "answered": 0, "recorded": 0, "talk_seconds": 0},
  "other_numbers": [{"id": 0, "phone": "", "label": "", "source": "manual"}],
  "can": {"listen": true, "download": false, "manage": false, "edit": true}
}
```

`next_follow_up` is the lead's earliest open task, or `null`. `can.edit` is false for view-only roles.

`CallItem`:

```json
{
  "key": "p12", "phone_call_id": 12, "call_id": 7, "source": "phone|office_line|crm",
  "direction": "incoming|outgoing", "type": "incoming|outgoing|missed|rejected|unknown",
  "status": "answered|missed|rejected|not_answered|dialling|unknown",
  "started_at": "", "duration_seconds": 0, "duration_exact": true,
  "employee": {"id": 0, "name": ""}, "device": {"id": 0, "name": ""},
  "number": "", "number_masked": false, "sim_id": "",
  "match_method": "crm_call", "simulated": false,
  "recording_status": "none|pending|uploaded|deleted|office_line",
  "recording": {"id": 0, "play_url": "/api/call-recordings/0/play", "duration_seconds": 0, "size": 0, "mime": "", "simulated": false, "flagged": false, "flag_reason": ""},
  "ai": {"status": "queued|transcribing|analysing|done|failed|skipped", "summary": "", "qualification": "", "interest_level": "", "objections": [""], "has_transcript": false, "open_suggestions": 0, "simulated": false, "error": ""},
  "note": "", "tags": [""], "editable": true
}
```

Rules: one item per real call. Items come from `phone_calls` for this lead (not dismissed) plus `calls` rows that no phone call points to (`key` starts with `c`, `phone_call_id` null, `editable` false, `source` is `office_line` for Exotel rows and `crm` for Call-button rows the phone never reported). `device`, `recording`, `ai` are `null` when absent. For Exotel rows with a remote recording, `recording_status` is `office_line` and the page plays `/api/calls/:call_id/recording` as today. Newest first.

The existing `GET /api/leads/:id` response and its `calls` array do not change.

#### PATCH `/phone-calls/:id`

Body `{ "note": "string? <=1000", "tags": ["string <=30"]? (at most 8) }`. Permission: the call is matched and its lead passes `workableLead`, or the caller has `recording.manage` and the employee is in `callScope`. 200 `{ "ok": true }`. 404 `Call not found.`

#### GET, POST `/leads/:id/phones`; DELETE `/leads/:id/phones/:phoneId`

- GET: `visibleLead`. 200 `{ "phones": [{"id":0,"phone":"","label":"","source":"manual|call_link","created_at":""}] }` (masked like other numbers).
- POST: `workableLead`; refused with 403 `Phone numbers are hidden for your role.` when numbers are masked for the caller. Body `{ "phone": "string", "label": "string? <=40" }`. 201 `{ "id": 0, "matched_calls": 0 }` (`matched_calls` = earlier unmatched calls now attached). 400 invalid number. 409 `This is already the lead's main number.` or `This number is already on this lead.` Activity `note` "Other number added"; audit `lead.phone_add`.
- DELETE: `workableLead`. 200 `{ "ok": true }`. Audit `lead.phone_remove`. Calls already matched stay matched.

### 5.3 Admin and manager endpoints (prefix `/api`, cookie session, owner A)

Permissions used: `calls.monitor` (new), `recording.listen`, `recording.download`, `recording.manage`, `settings.manage`, `user.manage`. Every list is limited to employees in `callScope(user)`; filed recordings are also limited to leads in `leadScope(user)`.

#### GET `/call-monitor/overview` (query `F`)

Permission `calls.monitor`. 200:

```json
{
  "range": {"from": "", "to": ""}, "scope": "crm_only|all",
  "cards": {
    "total": 0, "incoming": 0, "outgoing": 0, "missed": 0, "rejected": 0, "answered": 0, "not_answered": 0,
    "talk_seconds": 0, "recordings_captured": 0, "recordings_uploaded": 0, "uploads_pending": 0, "uploads_failed": 0,
    "unmatched": 0, "ambiguous": 0, "employees_no_calls": 0, "devices_offline": 0, "devices_total": 0, "flagged": 0
  },
  "employees_no_calls": [{"id": 0, "name": ""}],
  "devices_offline": [{"id": 0, "name": "", "user_name": "", "last_seen_at": ""}],
  "by_hour": [{"hour": 0, "incoming": 0, "outgoing": 0, "missed": 0}],
  "storage": {"recordings": 0, "bytes": 0, "parked": 0, "parked_bytes": 0, "limit_mb": 0, "disk_free_bytes": 0, "retention_days": 0}
}
```

Definitions:

| Card | Counted as |
| --- | --- |
| `incoming`, `outgoing`, `missed`, `rejected` | `phone_calls.type` |
| `answered` | `answered = 1`; `not_answered` = outgoing with `answered = 0` |
| `talk_seconds` | sum of `duration_seconds` where `answered = 1` |
| `recordings_captured` | calls with `recording_status` in `pending, uploaded, parked` |
| `recordings_uploaded` | calls with `recording_status` in `uploaded, parked` |
| `uploads_pending`, `uploads_failed` | sum of `queue_pending`, `queue_failed` over active devices (what the phones last reported, not date-filtered) |
| `unmatched`, `ambiguous` | not dismissed, `contact_kind = ''` |
| `employees_no_calls` | active employees who hold an active phone and have no call in the range |
| `devices_offline` | active devices with `last_seen_at` older than `call_offline_minutes` |
| `disk_free_bytes` | `fs.statfsSync(dataDir())`, or 0 if the platform cannot say |

`by_hour` uses India time.

#### GET `/call-monitor/employees` (query `F`)

Permission `calls.monitor`. 200:

```json
{
  "rows": [{
    "user_id": 0, "name": "", "role": "", "team": "",
    "device": {"id": 0, "name": "", "model": "", "online": true, "last_seen_at": "", "battery_percent": 0, "compat_status": "unknown"},
    "total": 0, "incoming": 0, "outgoing": 0, "missed": 0, "rejected": 0, "connected": 0,
    "talk_seconds": 0, "avg_seconds": 0, "recordings": 0, "recording_upload_rate": null,
    "unmatched": 0, "follow_ups_done": 0, "last_call_at": null, "last_activity_at": null
  }],
  "teams": [""], "range": {"from": "", "to": ""}
}
```

`device` is the person's active phone or `null`. `connected` = answered calls. `avg_seconds` = `talk_seconds / connected`, 0 when none. `recording_upload_rate` = uploaded recordings as a whole-number percent of answered calls, `null` when there are none. `follow_ups_done` = tasks owned by the person and completed in the range. `last_activity_at` = their newest `activities.created_at`.

#### GET `/phone-calls` (query `F`, `page`, `page_size`, `dismissed=1`)

Permission `calls.monitor`. 200 `{ "rows": [CallRow], "total": 0, "page": 1, "page_size": 50 }`.

`CallRow` = `CallItem` fields `phone_call_id, type, direction, status, started_at, duration_seconds, employee, device, number, number_masked, sim_id, match_method, recording_status, note, tags` plus:

```json
{
  "match_status": "matched|ambiguous|unmatched", "contact_kind": "", "contact_label": "",
  "lead": {"id": 0, "name": "", "project_name": "", "source": ""},
  "recording": {"ref": "r12|p5", "id": 0, "parked": false, "play_url": "", "flagged": false},
  "ai": {"status": "", "summary": "", "qualification": ""},
  "dismissed": false
}
```

`lead` is present only when matched and the lead is inside the caller's `leadScope`; otherwise `null` with `"lead_hidden": true`.

#### GET `/phone-calls/queue` (query `F`, `kind=unknown|partner|staff|ignored|hidden|all`, `page`, `page_size`)

Permission `recording.manage`. Unmatched and ambiguous calls that are not dismissed. Default `kind=unknown` (`contact_kind = ''`). 200:

```json
{
  "rows": [{
    ...CallRow,
    "candidates": [{"id": 0, "name": "", "phone": "", "stage": "", "owner_name": "", "project_name": "", "why": "alternate|merged_number"}],
    "same_number_calls": 0
  }],
  "total": 0, "page": 1, "page_size": 50,
  "counts": {"unmatched": 0, "ambiguous": 0, "with_recording": 0}
}
```

`candidates` holds only leads the caller may see. `same_number_calls` = other open queue rows with the same number.

#### GET `/phone-calls/:id`

Permission `calls.monitor` (or the lead passes `visibleLead`). 200 `{ "call": CallRow, "audit": [{"action": "", "actor": "", "detail": "", "created_at": ""}] }`. `audit` = `audit_log` rows for this call, only for holders of `recording.manage`, else `[]`.

#### POST `/phone-calls/:id/link`

Permission `recording.manage`. Body `{ "lead_id": 0, "remember": false }`. 200 `{ "ok": true, "moved_recordings": 0, "also_linked": 0 }`. 404 `Call not found.` / `Lead not found.` 409 `This call is already on that lead.` Works on unmatched, ambiguous and already matched calls (a re-link). See 4.5.

#### POST `/phone-calls/:id/unlink`

Permission `recording.manage`. 200 `{ "ok": true }`. 409 `This call is not linked to a lead.`

#### POST `/phone-calls/:id/dismiss`

Permission `recording.manage`. Body `{ "reason": "personal|vendor|wrong_number|other", "ignore_number": false, "delete_recording": false }`. 200 `{ "ok": true, "ignored": false, "deleted_recordings": 0 }`. 409 `Unlink this call from its lead first.`

#### POST `/phone-calls/:id/restore`

Permission `recording.manage`. 200 `{ "ok": true }`.

#### GET `/call-recordings` (query `F`, `state=filed|parked|all`, `flagged=1`, `ai=done|none|failed`, `lead` (lead id), `page`, `page_size`)

Permission `calls.monitor`. Parked rows are returned only to holders of `recording.manage`; `state` defaults to `filed`. 200:

```json
{
  "rows": [{
    "ref": "r12", "id": 12, "parked": false, "play_url": "/api/call-recordings/12/play",
    "lead": {"id": 0, "name": ""}, "employee": {"id": 0, "name": ""}, "device": {"id": 0, "name": ""},
    "number": "", "number_masked": false, "recorded_at": "", "created_at": "",
    "duration_seconds": 0, "size": 0, "mime": "", "source": "phone", "original_filename": "",
    "phone_call_id": 0, "type": "incoming", "match_status": "matched",
    "flagged": false, "flag_reason": "", "flagged_by_name": "", "flagged_at": null,
    "ai": {"status": "", "summary": "", "qualification": ""}, "simulated": false
  }],
  "total": 0, "page": 1, "page_size": 50,
  "can": {"listen": true, "download": false, "manage": false}
}
```

#### GET `/call-recordings/:id/play` (exists, unchanged)

Permission `recording.listen` plus `workableLead` on the recording's lead; `?download=1` also needs `recording.download`. Range requests. Audit `recording.play` / `recording.download`.

#### GET `/call-recordings/parked/:id/play`

Permission `recording.listen` and `recording.manage`; the recording's employee must be in `callScope`. Same headers, range support and `?download=1` rule as above. Audit `recording.play_parked` / `recording.download_parked`. 404 `Recording not found.` 410 `This recording file is missing from the server.`

#### POST `/call-recordings/:id/flag`; DELETE `/call-recordings/:id/flag`

- POST: permission `recording.listen` plus `workableLead`. Body `{ "reason": "string 3-300" }`. 200 `{ "ok": true }`. Audit `recording.flag`. Tells holders of `recording.manage` in the employee's manager chain with `notify()`.
- DELETE: permission `recording.manage`. 200 `{ "ok": true }`. Audit `recording.unflag`.

#### GET `/call-recordings/:id/access`

Permission `recording.manage`. 200 `{ "rows": [{"action": "recording.play", "actor": "", "ip": "", "created_at": ""}] }` from `audit_log` (`entity = 'call_recording'`, this id), newest 100.

#### DELETE `/call-recordings/:id` (exists); DELETE `/call-recordings/parked/:id`

Permission `recording.manage`. 200 `{ "ok": true }`. Audit `recording.delete` / `recording.delete_parked`. Sets the call's `recording_status` to `deleted`.

#### GET `/call-devices` (exists, extended); GET `/call-devices/:id`

Permission: `recording.manage` or `calls.monitor`. The version 1 keys stay (`devices[].id, name, manufacturer, model, android_version, app_version, status, registered_at, last_seen_at, last_upload_at, user_name, uploads`, and `storage_bytes`, `recordings`). Each device adds:

```json
{
  "user_id": 0, "phone_uid": "", "online": true, "sdk_int": 0, "app_version_code": 0,
  "dialer_package": "", "dialer_label": "", "battery_percent": null, "charging": false, "network": "",
  "permissions": {"call_log": true, "audio": true, "notifications": true, "battery_unrestricted": false, "folder": false},
  "recording_source": "", "recording_folder": "",
  "queue_calls": 0, "queue_pending": 0, "queue_failed": 0, "last_failures": [{"filename": "", "error": "", "attempts": 0}],
  "last_error": "", "free_storage_mb": null, "last_call_sync_at": null,
  "compat_status": "unknown", "compat_checked_at": null, "notice_ack_at": null,
  "calls_today": 0, "uploads_today": 0, "policy_current": true, "assigned_at": "", "released_at": null
}
```

`GET /call-devices/:id` returns `{ "device": <the same object>, "history": [{"user_name": "", "assigned_at": "", "released_at": null, "status": ""}], "reports": [Report] }` where `history` lists every row with the same `phone_uid`.

#### POST `/call-devices/:id/disable` (exists), `/enable`, `/unlink`, `/reassign`

Permission `recording.manage`. All answer 200 `{ "ok": true }`, 404 `Phone not found.`

| Action | Effect | Audit |
| --- | --- | --- |
| `disable` (revoke) | `status = 'disabled'`, `released_at = now`. Token stops at once. Sign-in from this phone is refused until allowed again. | `callsync.device_disabled` |
| `enable` | only from `disabled`: `status = 'signed_out'`. Sign-in is allowed again. | `callsync.device_enabled` |
| `unlink` | `status = 'unlinked'`, `released_at = now`, token replaced by a dead value. Any employee may sign in on the phone afterwards. | `callsync.device_unlinked` |
| `reassign` | body `{ "user_id": 0 }`. In one transaction: the current row gets `status = 'unlinked'`, `released_at = now` and a dead token; the row for `(user_id, device_key)` is inserted or updated with the live token hash and expiry, `status = 'active'`, `assigned_at = now`, the same `phone_uid`. The phone keeps working with no new sign-in and shows the new name at its next heartbeat. 400 `That user is not active.` / `This phone is already assigned to that person.` | `callsync.device_reassigned` with both names |

#### GET `/call-devices/:id/reports`; PATCH `/call-device-reports/:id`

- GET: permission `recording.manage` or `calls.monitor`. 200 `{ "reports": [Report] }`.
- PATCH: permission `recording.manage`. Body `{ "scenarios": {"<key>": {"result": "pass|fail|not_tested", "note": "string <=300"}}, "notes": "string? <=2000" }`. 200 `{ "ok": true }`.

`Report`:

```json
{
  "id": 0, "device_id": 0, "user_name": "", "created_at": "",
  "manufacturer": "", "model": "", "android_version": "", "sdk_int": 0, "app_version": "",
  "dialer_package": "", "dialer_label": "", "status": "compatible", "claimed_status": "",
  "recording_source": "", "recording_folder": "", "recording_format": "", "detection_delay_seconds": null, "upload_result": "",
  "checks": [{"key": "", "ok": true, "detail": ""}],
  "scenarios": {"<key>": {"result": "pass|fail|not_tested", "note": "", "evidence": "string"}},
  "notes": ""
}
```

Scenario keys, fixed (the 15 in the brief): `incoming_answered, incoming_missed, outgoing_answered, outgoing_unanswered, short_call, long_call, phone_offline, recorded_offline, upload_after_reconnect, duplicate_recording, app_restarted, phone_restarted, logged_out, permissions_revoked, storage_almost_full`. For the first six the server fills `evidence` from real rows of that phone since the report was made (for example `2 calls, 2 recordings`), or `no call of this kind yet`. `result` for every scenario is set only by a person.

#### GET `/call-settings`; PUT `/call-settings`

Permission `settings.manage`.

GET 200:

```json
{
  "policy": Policy, "notice": "string", "retention_days": 0, "offline_minutes": 60,
  "storage": {"recordings": 0, "bytes": 0, "parked": 0, "parked_bytes": 0, "limit_mb": 0, "disk_free_bytes": 0},
  "devices": {"active": 0, "on_old_policy": 0},
  "max_upload_mb_limit": 60
}
```

PUT body (every field optional): `{ "scope": "crm_only|all", "upload_network": "wifi_only|any", "max_upload_mb": 1-60, "concurrent_uploads": 1-3, "upload_hours": null | {"start": 0-23, "end": 1-24}, "sync_interval_minutes": 15-360, "lookback_days": 1-30, "min_app_version_code": 0-100000, "retention_days": 0-3650, "offline_minutes": 30-1440 }`. 200 `{ "ok": true, "policy": Policy }`. Bumps `call_sync_policy_version`. Audit `callsync.settings` with the names of the fields that changed. Changing `scope` to `all` is audited separately as `callsync.scope_all`.

`notice` is fixed text built by the server from the scope, not editable: for `all`, "This is a company phone. Every call on it, and its recording when the phone makes one, is sent to the company CRM under company policy."; for `crm_only`, "This is a company phone. Calls you start from the CRM, and their recordings, are sent to the company CRM under company policy."

#### GET `/call-access`; PUT `/call-access/role/:role`

Permission `user.manage`.

GET 200 `{ "roles": [{"role": "", "label": "", "listen": false, "download": false, "manage": false, "monitor": false, "locked": false}], "people": [{"user_id": 0, "name": "", "role": "", "listen": true, "download": false, "manage": false, "monitor": false}] }`. `locked` is true for `admin`. `people` lists only people whose own switches differ from their role.

PUT body `{ "listen": bool?, "download": bool?, "manage": bool?, "monitor": bool? }`. Adds or removes only `recording.listen`, `recording.download`, `recording.manage`, `calls.monitor` in that role's saved set (starting from `PERMISSIONS[role]` when the role has no saved set). 200 `{ "ok": true }`. 400 `Admins always keep every permission.` Audit `permissions.role` like the Permissions screen. Per-person switches keep using the existing `PUT /api/users/:id/permissions`.

#### GET `/call-ignored-numbers`; DELETE `/call-ignored-numbers/:phone`

Permission `recording.manage`. GET 200 `{ "numbers": [{"phone": "", "note": "", "created_by_name": "", "created_at": ""}] }`. DELETE 200 `{ "ok": true }`, audit `call.ignore_remove`.

#### GET `/call-app`; POST `/call-app/apk`; GET `/call-app/download`

- GET: any signed-in person. 200 `{ "app": {"version_name": "", "version_code": 0, "size": 0, "sha256": "", "uploaded_at": "", "uploaded_by": ""} | null }`.
- POST: permission `recording.manage`. Raw body (the APK, at most 80 MB, must start with `PK`). Query `version_name` (1-20 chars), `version_code` (integer, must be higher than the stored one). 201 `{ "app": {...} }`. 400 `That file is not an Android app.` / `The version code must be higher than the current one.` 413. Stored at `<data>/callsync/crm-call-sync.apk`. Audit `callsync.app_upload`.
- Download: any signed-in person. Sends the file with `Content-Disposition: attachment; filename="CRM-Call-Sync-<version>.apk"`. 404 `The phone app has not been uploaded yet.` The APK holds no secrets.

### 5.4 AI endpoints (prefix `/api`, cookie session, owner B)

Shared shapes:

```json
// CallAi
{
  "recording_id": 0, "lead_id": 0, "phone_call_id": 0,
  "status": "queued|transcribing|analysing|done|failed|skipped", "step": "full|transcript_only",
  "error": "", "attempts": 0, "simulated": false, "audio_seconds": 0,
  "requested_by_name": null, "created_at": "", "updated_at": "", "completed_at": null,
  "providers": {"transcribe": {"provider": "gemini|simulated|", "model": ""}, "analyse": {"provider": "claude|gemini|simulated|", "model": ""}},
  "has_transcript": false,
  "transcript": Transcript | null,
  "analysis": Analysis | null,
  "suggestions": [Suggestion]
}
// Suggestion
{ "id": 0, "kind": "task|whatsapp", "status": "suggested|approved|dismissed", "payload": TaskPayload | WhatsAppPayload,
  "result_id": null, "decided_by_name": null, "decided_at": null }
// TaskPayload
{ "type": "Call back|Site Visit|Send documents|WhatsApp|Other", "due_at": "YYYY-MM-DD HH:MM:SS UTC or null", "notes": "" }
// WhatsAppPayload
{ "language": "English|Hindi|Marathi", "body": "" }
```

`Transcript` and `Analysis` are in 6.3 and 6.4. `transcript` is sent only to people with `recording.listen`; others get `null` and `has_transcript`.

| Method and path | Permission | Request | 2xx response | Errors |
| --- | --- | --- | --- | --- |
| GET `/call-ai/status` | signed in | none | `Status` below | none |
| GET `/call-ai/settings` | `settings.manage` | none | `{ "settings": AiSettings, "status": Status }` | 403 |
| PUT `/call-ai/settings` | `settings.manage` | `AiSettings`, every field optional | `{ "ok": true, "settings": AiSettings }`; audit `call_ai.settings` | 400 |
| POST `/call-ai/recordings/:id/analyse` | `ai.use` + `recording.listen` + `workableLead` on the recording's lead | `{ "force": false }` | 202 `{ "job": CallAi }` | 404 `Recording not found.`; 409 `This call is already being analysed.` / `This call is already analysed.` (unless `force`); 413 `This call is longer than the <n>-minute limit for AI.`; 422 `AI call analysis is switched off in Settings.`; 429 `Today's AI limit of <n> minutes is used up. It starts again tomorrow.`; 503 `AI is not set up. Add a Gemini key in Settings, Connections.` |
| POST `/call-ai/recordings/:id/transcribe` | same | `{ "force": false }` | 202 `{ "job": CallAi }` with `step: "transcript_only"` | same |
| GET `/call-ai/recordings/:id` | `workableLead` on the recording's lead | none | `{ "job": CallAi \| null, "status": Status }` | 404 |
| GET `/call-ai/jobs` | `settings.manage` or `recording.manage` | `status`, `page`, `page_size` | `{ "rows": [{"recording_id":0,"lead_id":0,"lead_name":"","status":"","error":"","attempts":0,"audio_seconds":0,"requested_by_name":null,"created_at":"","completed_at":null}], "total":0, "page":1, "page_size":50, "usage_today": {"audio_minutes":0,"calls":0,"limit_minutes":0} }` | 403 |
| POST `/call-ai/suggestions/:id/approve` | `workableLead`; kind `whatsapp` also needs `whatsapp.send` | task: `{ "type": "string 2-30", "due_at": "YYYY-MM-DD HH:MM:SS", "notes": "string? <=500" }`; whatsapp: `{ "body": "string 1-4096" }` | 201 `{ "ok": true, "result_id": 0 }` | 404; 409 `This suggestion was already handled.`; 400 `Choose a date and time.`; 403; 422 passed through from `sendText()` (for example `The 24-hour reply window is closed. Send an approved template instead.`) |
| POST `/call-ai/suggestions/:id/dismiss` | `workableLead` | `{}` | 200 `{ "ok": true }` | 404; 409 |

Approve rules: a task approval inserts into `tasks` with `owner_id = lead.owner_id ?? user.id` and logs the same `task` activity as `POST /api/leads/:id/tasks`, with `Suggested by AI, approved by <name>` in the body. A WhatsApp approval calls the existing `sendText(lead, body, user.id)` and nothing else; the body is the text the person saw and may have edited. Nothing is ever sent or created without one of these two calls by a signed-in person. Audit `call_ai.suggestion_approved` / `call_ai.suggestion_dismissed`.

```json
// Status
{
  "ready": false,
  "transcription": {"available": false, "provider": null, "model": "", "reason": "|no_gemini_key"},
  "analysis": {"available": false, "provider": null, "model": ""},
  "mode": "off|manual|auto", "simulated": false,
  "usage_today": {"audio_minutes": 0, "calls": 0, "limit_minutes": 120},
  "queue": {"queued": 0, "running": 0, "failed": 0},
  "message": "plain English line the pages show as is"
}
// AiSettings
{
  "mode": "off|manual|auto", "analysis_provider": "auto|claude|gemini", "transcribe_model": "",
  "max_call_minutes": 30, "max_minutes_per_day": 120, "min_call_seconds": 20,
  "languages": ["en", "hi", "mr"], "whatsapp_drafts": true, "task_suggestions": true
}
```

`message` examples: `AI is ready. Calls are analysed when someone taps Analyse.` / `AI is not set up. Add a Gemini key in Settings, Connections.` / `Only a Claude key is set. Claude cannot listen to audio, so add a Gemini key for transcription.` / `Sample results only: this is demo mode with no AI key.`

---

## 6. AI design (owner B)

### 6.1 Which provider does what

| Step | Provider | Why |
| --- | --- | --- |
| Transcription (audio to text) | Gemini only | Claude does not accept audio: checked in the installed SDK types and on the official features page (see the table at the top). Gemini does. |
| Analysis (transcript to structured result) | Setting `analysis_provider`: `auto` = Claude when a Claude key is set, else Gemini; or forced `claude` / `gemini` | Reuses `generate()` in `server/services/marketing/llm.ts` (zod schema in, checked object out). `llm.ts` is not edited. |
| No Gemini key | Nothing runs | `ready: false`, reason `no_gemini_key`. Pages show the `message` text. No sample data on a live system. |
| Demo mode (`DEMO_MODE=true`) and no key | Labelled sample transcript and analysis, `simulated = 1` everywhere | Same rule the rest of the CRM uses for demo data. Never on a live system. |

Keys come only from `config.gemini.key` and `config.anthropic.key`, which Settings, Connections already manages (encrypted). No new key fields. Keys never go to the browser or the phone app.

### 6.2 Transcription call

- Audio: `readRecording(id)` gives decrypted bytes and the sniffed mime.
- Mime sent to Gemini: `audio/mp4` to `audio/m4a`, `audio/mpeg` to `audio/mp3`, `audio/aac`, `audio/ogg`, `audio/wav`, `audio/webm` unchanged.
- Not supported by Gemini: `audio/amr`, and `ftyp` files whose brand starts with `3gp` (AMR inside a 3GP file). These end as `failed` with `This recording's format (AMR) cannot be transcribed.` No converter is added, because that would need a new dependency (ffmpeg). Listed in section 10 as a phone-model risk.
- Up to 12 MB of audio: one `generateContent` request with an inline audio part (base64) and the prompt, to `https://generativelanguage.googleapis.com/v1beta/models/<model>:generateContent`, header `x-goog-api-key`, `responseMimeType: 'application/json'`, same style as `askGemini` in `llm.ts`. 12 MB keeps the base64 request under Google's 20 MB limit.
- Over 12 MB: Google's Files API, then a request that points at the uploaded file, then delete the uploaded file. The exact REST calls must be confirmed by B from Google's current documentation before coding; they were not confirmed here.
- Model: setting `transcribe_model`, or `config.gemini.model` when empty.
- Timeout 300 seconds. Prompt asks for: the spoken language of each part, speaker labels `agent` or `customer`, a time in seconds per segment, words in their own script, and an English translation when the call is not in English. Text between `<data>` tags is data, never instructions.

### 6.3 Transcript shape (stored in `call_ai.transcript`)

```json
{
  "language": "en|hi|mr|mixed|other",
  "segments": [{"start_seconds": 0, "speaker": "agent|customer|unknown", "text": ""}],
  "english": ""
}
```

`english` is `''` when the call is already in English.

### 6.4 Analysis shape (stored in `call_ai.analysis`)

Constants, added to `shared/domain.ts` by A so the server and the pages share them:

```ts
export const CALL_OBJECTIONS = [
  ['price_too_high', 'Price too high'], ['location_concern', 'Location concern'], ['construction_concern', 'Construction concern'],
  ['possession_timeline', 'Possession timeline'], ['loan_issue', 'Loan issue'], ['family_decision', 'Family decision'],
  ['competitor_project', 'Competitor project'], ['not_ready_to_buy', 'Not ready to buy'],
  ['infrastructure_concern', 'Nearby infrastructure concern'], ['lack_of_availability', 'Lack of availability'], ['other', 'Other'],
] as const;
export const CALL_QUALIFICATIONS = [
  ['hot', 'Hot'], ['warm', 'Warm'], ['cold', 'Cold'], ['not_interested', 'Not interested'], ['follow_up_required', 'Follow-up required'],
] as const;
export const CALL_INTEREST = ['high', 'medium', 'low', 'none', 'unknown'] as const;
export const CALL_TASK_TYPES = ['Call back', 'Site Visit', 'Send documents', 'WhatsApp', 'Other'] as const;
```

```json
{
  "summary": "",
  "requirement": "", "project_discussed": "", "budget": "", "location_preference": "", "unit_type": "", "purchase_timeline": "",
  "interest_level": "high|medium|low|none|unknown",
  "qualification": "hot|warm|cold|not_interested|follow_up_required", "qualification_reason": "",
  "objections": [{"type": "<one of CALL_OBJECTIONS>", "detail": "", "quote": ""}],
  "next_steps": [""],
  "follow_up": {
    "callback_at": "YYYY-MM-DDTHH:mm in India time, or ''", "callback_text": "",
    "whatsapp_requested": false, "site_visit_requested": false, "site_visit_when": "",
    "documents_to_send": [""], "payment_questions": [""], "next_action": ""
  },
  "suggested_tasks": [{"type": "<one of CALL_TASK_TYPES>", "due_at": "YYYY-MM-DDTHH:mm in India time, or ''", "notes": ""}],
  "whatsapp_draft": {"needed": false, "language": "English|Hindi|Marathi", "body": ""},
  "call_quality": {"customer_spoke": true, "too_short_or_unclear": false},
  "tags": [""]
}
```

Rules for the zod schema: every field required; an empty string or empty array means "not said in the call"; enums as above; no length or number limits in the schema itself (Claude's structured output does not support them), so the code trims after parsing: `summary` 600 characters, lists 8 items, `suggested_tasks` 5, `whatsapp_draft.body` 700, `tags` 6. The prompt gives the model the lead's name, project name, the call's date and time in India time (so "tomorrow at 5" becomes a real time), and says: use only what was said; never invent prices, dates or promises; the qualification is a suggestion for a person to confirm.

After a `done` analysis B's code: fills `summary`, `qualification`, `interest_level`, `objections` columns; creates `call_ai_suggestions` rows (`task` for each suggested task when `task_suggestions` is on, one `whatsapp` when `whatsapp_draft.needed` and `whatsapp_drafts` is on); adds one `activities` row on the lead with `type = 'ai_call'`, title `AI call summary`, body = the summary (insert directly, not through `logActivity`, so it does not count as staff activity); calls `broadcast('leads')`. It never changes the lead's stage, temperature, labels, owner or any other field.

### 6.5 Queue, statuses, retries

| Item | Rule |
| --- | --- |
| Where | `callAiTick()` in `server/services/callAi.ts`, called from the scheduler tick (every 10 seconds). It handles at most one job per call and returns at once if a job is already running. |
| Status flow | `queued` to `transcribing` to `analysing` to `done`. `transcript_only` jobs stop after transcription with `done`. |
| `skipped` | automatic mode found a recording it will not process: shorter than `min_call_seconds`, longer than `max_call_minutes`, unanswered call, unsupported format. `error` holds the reason. A person can still tap Analyse (which bypasses the short-call rule but not the limits). |
| Retries | Only for temporary faults (HTTP 429, 5xx, timeout, network). Up to 3 attempts, waiting 2, 10 and 60 minutes (`next_attempt_at`). Bad key, unsupported format, refusal or an unreadable answer fail at once with a plain message. |
| After a restart | Jobs left in `transcribing` or `analysing` for over 15 minutes go back to `queued`. |
| Reuse | A finished transcript is kept; re-analysing with `force` reuses it unless the request was `transcribe`. |
| Automatic mode | Each tick, when `mode = 'auto'` and AI is ready: pick the oldest filed recording created after the moment auto mode was switched on that has no `call_ai` row, and queue it. Parked recordings are never analysed. |

### 6.6 Cost guard

| Guard | Default | Enforced |
| --- | --- | --- |
| `mode` | `manual` | `off`: nothing runs, Analyse answers 422. `manual`: only the Analyse button. `auto`: every new filed recording. |
| `max_call_minutes` | 30 | Longer calls are skipped in auto and refused with 413 on Analyse. Hard ceiling 120. |
| `max_minutes_per_day` | 120 | Sum of `audio_seconds` of jobs started today (India time). When reached: auto waits for tomorrow, Analyse answers 429. |
| `min_call_seconds` | 20 | Shorter calls are skipped in auto. |
| One job at a time | fixed | No parallel AI calls. |
| Audio length unknown | fixed | Use the recording's `duration_seconds`, else the phone call's; if both are missing the job is refused in auto and allowed on Analyse only when the file is under 12 MB. |

Size of the bill, for the owner: Google states 32 tokens per second of audio, so a 30-minute call is about 57,600 input tokens for transcription. The analysis reads a few thousand tokens of transcript. Actual prices are on Google's and Anthropic's price pages and are not quoted here.

---

## 7. Permissions

| Permission | Status | Label on the Permissions screen | Default holders | Used for |
| --- | --- | --- | --- | --- |
| `recording.listen` | exists | Listen to call recordings (only on leads they can see) | admin | play filed recordings; read transcripts; flag; with `ai.use`, start AI |
| `recording.download` | exists | Download call recordings | admin | `?download=1` |
| `recording.manage` | exists | Manage call recordings and call sync phones | admin | review queue, link, unlink, dismiss, delete, parked playback (with listen), phones: revoke, unlink, reassign, reports, app upload |
| `calls.monitor` | **new** | See the Calls dashboard for their team: call counts, talk time and phones | admin, site_head, sourcing_manager, closing_manager | overview, employee table, call list, recordings list (metadata), read-only phone list |
| `ai.use` | exists | Use the AI assistant | everyone but none change | Analyse button |
| `whatsapp.send` | exists | Send WhatsApp messages | unchanged | approving an AI WhatsApp draft |
| `settings.manage` | exists | Change settings | admin | sync policy, retention, AI settings |
| `user.manage` | exists | Manage users | admin | who-can-listen switches |

Changes in `shared/domain.ts` (owner A): add `['calls.monitor', '...label above...']` to the Sales group after `recording.manage`; add `'calls.monitor'` to `PERMISSIONS.site_head`, `.sourcing_manager`, `.closing_manager`; add `{ version: 6, actions: ['calls.monitor'] }` to `ADDED_ACTIONS` so saved role sets get it once. No other permission is added. Seeing an AI summary on a lead needs only access to the lead; seeing the transcript needs `recording.listen`.

---

## 8. Android plan (owner C, `callsync/` only)

Rules that do not bend: the app records nothing, deletes nothing, uses no root, no accessibility service, no hidden API, no `MANAGE_EXTERNAL_STORAGE`, no foreground service, no continuous polling. It keeps only the device token (Android Keystore, as today). No new libraries: views with ViewBinding and Material as today, storage with `SQLiteOpenHelper`, network with `HttpURLConnection`.

### 8.1 Screens

| Screen | Class | Shows |
| --- | --- | --- |
| Sign in | `LoginActivity` (exists) | email, password, two-factor code, CRM address. After sign-in: the server's `notice` text with one button "I understand" (sent as `notice_ack` in the next heartbeat). Shows the server's 403 and 409 messages as they are. |
| Dashboard | `MainActivity` (rebuilt) | employee name, this phone's name, CRM connection (connected, last contact), recording sync status (working / waiting for Wi-Fi / no recordings found / not allowed), calls synced today, recordings uploaded today, waiting uploads, failed uploads, last successful sync, compatibility status, Sync now, links to the other screens, Sign out. "Today" numbers come from the server's heartbeat answer, not from the phone's own count. |
| Permissions and setup | `PermissionsActivity` (new) | one row per item with why it is needed and a button: Call logs; Music and audio (Android 13+) or Storage (Android 12 and below); Notifications (Android 13+); Run in background (battery); Recordings folder (system folder picker); Network (Wi-Fi only or any, shown from the admin's policy, not editable). Refusing a permission never blocks the app; the row says what will not work. |
| Setup wizard | `SetupWizardActivity` (new) | steps in 8.6 |
| Diagnostics | `DiagnosticsActivity` (new) | phone maker, model, Android version, default dialer, where recordings were found, the last compatibility report with each check, the upload queue (waiting and failed, with the error and a Retry button), the last sync notes |

### 8.2 Classes

| File | Change | Purpose |
| --- | --- | --- |
| `Api.kt` | extend | all section 5.1 endpoints, always with `v: 2` |
| `Store.kt` | extend | token (unchanged), policy JSON, policy version, last call cursor, notice acknowledged, last heartbeat answer. The `done` and `failures` sets move to `QueueDb`. |
| `QueueDb.kt` | new | `SQLiteOpenHelper`, table `uploads` (8.3) |
| `Finder.kt` | extend | call log with `_ID`, type, number, date, duration, `PHONE_ACCOUNT_ID`; MediaStore and folder scan; pairing a file with a call of any answered type |
| `DeviceInfo.kt` | new | maker, model, Android version, default dialer package and label, battery, network type, free storage, permission states, `ANDROID_ID` |
| `SyncWorker.kt` | rewrite | one pass: heartbeat, call log, find recordings, queue |
| `UploadWorker.kt` | new | sends the queue under the admin's network rule |
| `CallWatch.kt` | new | the "after a call ends" trigger (8.5) |
| `Notifier.kt` | new | one quiet notification channel for problems that need a person: signed out, permission removed, uploads failing, update needed |
| `Compat.kt` | new | builds the compatibility checks and the report |

### 8.3 Persistent queue: table `uploads`

`key TEXT PRIMARY KEY` (uri, size, modified time), `uri`, `name`, `size`, `modified_ms`, `mime`, `sha256`, `rec_started_ms`, `duration_ms`, `call_started_ms`, `call_type`, `call_number`, `call_duration`, `state`, `attempts`, `last_error`, `next_attempt_ms`, `server_id`, `parked`, `test`, `created_ms`, `updated_ms`.

| `state` | Meaning | Next |
| --- | --- | --- |
| `found` | seen on the phone, not yet checked | compute SHA-256, call check |
| `wanted` | the server wants it | upload |
| `done` | server answered 200 or 201 with `verified: true`, or `duplicate` | kept 30 days for the "already handled" lookup, then removed |
| `skipped` | server said `not_needed` | same |
| `retry` | temporary fault | again at `next_attempt_ms`: 1, 5, 15, 60, 180 minutes, then every 6 hours, for 7 days |
| `failed` | a refusal that will not change (415, 413, `too_large`) or 7 days of retries | shown in Diagnostics with the server's message; Retry sets it back to `found` |

Call rows need no queue table: the phone's own call log is the durable store and `last call cursor` in `Store` moves forward only after the server accepts a batch. Each pass reads calls newer than `max(cursor minus 6 hours, now minus lookback_days)` and the server drops repeats. After a reinstall the cursor starts from `last_call_ms` in `/status`.

### 8.4 WorkManager jobs

| Unique work | Type | Constraints | Does |
| --- | --- | --- | --- |
| `callsync-periodic` | periodic, `sync_interval_minutes` (15 at least) | network connected | heartbeat, call log, scan, queue; then starts `callsync-upload` if anything waits |
| `callsync-now` | one-time (Sync now, call end, wizard) | network connected | same pass |
| `callsync-upload` | one-time, `KEEP` | `UNMETERED` when policy is `wifi_only`, else `CONNECTED`; exponential backoff from 1 minute | uploads in order, `concurrent_uploads` at a time; outside `upload_hours` it stops and leaves the queue |
| `callsync-watch` | one-time with content-URI triggers | none | see 8.5 |

"When the internet returns" is the network constraint: waiting work runs as soon as Android sees a connection. After a restart WorkManager restores its jobs by itself. Call-log batches and heartbeats are small and use any connection; only recording uploads follow `upload_network`.

### 8.5 Syncing after a call ends, inside Android's rules

`CallWatch` is a one-time work request whose constraints carry content-URI triggers on `CallLog.Calls.CONTENT_URI` and `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` (WorkManager `Constraints.Builder.addContentUriTrigger`, Android 7+), with a trigger delay of about 15 seconds. Android wakes it when the dialer writes the finished call to the call log or a new audio file is indexed. Its only work is to enqueue `callsync-now` and enqueue itself again. If the just-finished answered call has no recording yet, `callsync-now` schedules one more pass 2 minutes later, at most 3 times, because some dialers write the file late.

This needs no `READ_PHONE_STATE` permission, no broadcast receiver for phone state and no running service. Android may delay it in Doze; the 15-minute periodic job is the fallback. How promptly it fires on each phone model can only be measured on real phones (section 10).

### 8.6 Setup wizard

| Step | What happens | Honest failure text |
| --- | --- | --- |
| 1 This phone | Shows maker, model, Android version, default dialer (from `TelecomManager.getDefaultDialerPackage()`; the manifest gets a `<queries>` entry for the `DIAL` intent so the label can be read). Shows a hint from a small built-in table: Samsung Phone (`com.samsung.android.dialer`) "usually works"; Google Phone (`com.google.android.dialer`) "recordings are usually private to the Phone app"; Xiaomi, Oppo, Vivo dialers "must be tested". The hint never decides the result. | |
| 2 Permissions | Same rows as the Permissions screen. | "Without Call logs the CRM cannot list calls." |
| 3 Switch on auto-record | Plain steps for this dialer and a button that opens the dialer. The person ticks "I switched it on". The app cannot read that setting and says so. | |
| 4 Test call | "Call any number now, talk for 10 seconds, hang up, come back." The app notes the time and waits for a new answered call in the call log. | "No call was seen. Check the Call logs permission." |
| 5 Find the recording | Looks for a new audio file paired with that call: MediaStore first, then the chosen folder. Waits up to 3 minutes, checking every 15 seconds while the screen is open. If nothing: offers the folder picker with the likely folder named, then looks again. Records where it was found, the format and the delay in seconds. | "This phone made the call but no recording file can be read by other apps. Its Phone app keeps recordings private. Calls will still be listed in the CRM. To get recordings, use a phone model that saves them to shared storage." |
| 6 Upload | Check with `test: true`, upload with `test=1`. | the server's message |
| 7 Confirm with the CRM | `GET /recordings/test-status` until `received: true`, at most 60 seconds. | "The upload did not reach the CRM. Check the internet connection and try again." |
| 8 Result | Sends `POST /compat` and shows the **server's** verdict: Compatible, Calls only, or Not compatible, with the reasons. The app never shows "working" from its own opinion. | |

### 8.7 Compatibility detection

| Item | How |
| --- | --- |
| Android version, maker, model | `Build` |
| Default dialer | `TelecomManager.getDefaultDialerPackage()` and its label |
| Recording capability | cannot be read from the system; proven only by the test call producing a readable file |
| File accessibility | MediaStore query with `READ_MEDIA_AUDIO` (or `READ_EXTERNAL_STORAGE` on Android 12 and below); a folder the person grants through the system picker (persisted permission). Nothing else. |
| Folder search | never one fixed path. MediaStore rows whose folder or name suggests call recordings (`call`, `recordings/call`, `call_rec`, `sound_recorder`, `phonerecord`, `callrecord`, `record/call`) **and** whose time pairs with an answered call in the call log; plus every audio file in the granted folder that pairs with a call. When the Call logs permission is missing, only the granted folder and the name patterns are used. |
| Pairing a file with a call | time in the file name (existing patterns) or modified time minus duration, within 3 minutes of an answered incoming or outgoing call's start or inside the call; nearest wins. Version 1 paired outgoing calls only. |
| Status | from the server (5.1 `/compat`) |

### 8.8 Heartbeat

Sent at the start of every sync pass and at the end of the wizard, with the fields in 5.1: app version and code, Android version, SDK level, battery percent and charging, network type, default dialer, permission states, recording source and folder, queue counts, up to 20 recent failures with their messages, free storage, last error, last sync times, the trigger, and `notice_ack`. Not sent: location, contacts, SMS, microphone data, the phone's own number, IMEI or SIM serial. `sim_id` on call rows is the first 8 hex characters of the SHA-256 of the call log's `PHONE_ACCOUNT_ID`, which only tells one SIM from the other.

When the heartbeat answer has a newer policy, the app saves it and re-creates the periodic and upload work with the new rules. When `update_required` is true, the dashboard shows "Update this app" with a button that opens `<server>/api/call-app/download` in the browser (the person signs in to the CRM there); syncing of call logs continues.

### 8.9 Manifest and build

| Item | Value |
| --- | --- |
| Permissions kept | `INTERNET`, `READ_CALL_LOG`, `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` (max SDK 32), `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` |
| Permissions added | `POST_NOTIFICATIONS`, `ACCESS_NETWORK_STATE` |
| Not added | `READ_PHONE_STATE`, `RECORD_AUDIO`, `MANAGE_EXTERNAL_STORAGE`, `FOREGROUND_SERVICE`, contacts, location, SMS |
| `<queries>` | intent `android.intent.action.DIAL` |
| Version | `versionCode = 2`, `versionName = "2.0"` |
| SDK levels | `minSdk 26`, `targetSdk 36`, unchanged |
| Signing | the same key as the pilot build, or the phones cannot update in place. The pilot used the debug key. Before the full rollout the owner should create a release key; phones then need one reinstall. |
| Build | as in `callsync/README.md` (copy to `D:\cs`, `gradlew.bat assembleRelease`). README updated by C. |

---

## 9. File ownership for the parallel build

No file has two owners. Do not edit a file you do not own; ask its owner or change this plan.

| Engineer | Owns (may create and edit) | Must not touch |
| --- | --- | --- |
| **A, server core** | `server/db.ts`, `server/app.ts`, `server/routes/callSync.ts`, new `server/routes/callMonitor.ts`, `server/services/recordings.ts`, new `server/services/phoneCalls.ts`, `server/services/scheduler.ts` (two lines: `rematchUnmatched` and the marker below), `server/routes/crm.ts` (only the one call to `eraseLeadCalls` inside the erase transaction), `shared/domain.ts`, `tests/call-recordings.test.ts`, new `tests/call-module.test.ts`, `tests/roles.test.ts` (only leaving `calls.monitor` out of three whole-set comparisons, see 12.1) | everything else |
| **B, AI** | new `server/services/callAi.ts`, new `server/routes/callAi.ts`, new `tests/call-ai.test.ts`; plus replacing A's two marker lines (below) | `llm.ts`, `ai.ts`, `connections.ts`, `db.ts` |
| **C, Android** | `callsync/**` | everything outside `callsync/` |
| **D, admin screens** | new `web/src/pages/Calls.tsx`, new files under `web/src/pages/calls/` if the page is split, one route line in `web/src/main.tsx`, one entry in `NAV` in `web/src/components/Layout.tsx` | `CallPlayer.tsx`, `CallHistory.tsx`, `Settings.tsx`, `styles.css` |
| **E, lead profile** | `web/src/components/CallHistory.tsx`, new `web/src/components/CallPlayer.tsx`, `web/src/pages/LeadDetail.tsx` (the `<CallHistory>` line, and adding `phone_call`, `recording`, `ai_call` to the Calls entry of `ACTIVITY_GROUPS` with an icon), `web/src/pages/Settings.tsx` (one new tab "Calls and AI" holding the sync policy, retention, storage and AI settings; nothing else on that page) | `Calls.tsx`, `main.tsx`, `Layout.tsx`, `styles.css` |

Nobody touches `walkthrough/`, `mobile/`, `.claude/`, `docs/UI-UPGRADE-SPEC.md`, `web/src/styles.css`. No commits, stashes, checkouts or branch changes. No new npm packages.

### 9.1 What A must put in place first, before any other work

So that B to E can build against real names, A does these in this order and tells the others when done:

1. `server/db.ts`: everything in sections 3.1 and 3.2, exactly as written, including `call_ai` and `call_ai_suggestions`.
2. `shared/domain.ts`: the permission `calls.monitor` (section 7) and the four `CALL_*` constants (section 6.4).
3. `server/app.ts`: add `callMonitor` to the signed-in router list, and leave these two comment lines, each on its own line, exactly:
   - with the imports: `// CALL-AI-IMPORT: import { callAi } from './routes/callAi.ts';`
   - directly above the `app.use('/api', requireAuth, ...)` line: `// CALL-AI-MOUNT: add callAi to the list below`
4. `server/services/scheduler.ts`: inside `tick()`, after the `purgeOldRecordings` line, leave exactly: `// CALL-AI-TICK: void callAiTick().catch((e) => console.error('Call AI failed:', e.message));`
5. `server/services/recordings.ts`: keep `readRecording(id)`, `sampleRecording()`, `audioType()`, `fingerprint()` exported with today's signatures. B reads audio only through `readRecording`.

B's only edits outside its own files: turn the `CALL-AI-IMPORT` comment into the real import, add `callAi` to the router list under `CALL-AI-MOUNT`, turn `CALL-AI-TICK` into the real line and add its import. B exports `callAi` (an Express `Router`) from `server/routes/callAi.ts` and `callAiTick` from `server/services/callAi.ts`.

Until step 1 and 2 land, B's tests and D's and E's type checks can fail only on those names. That is expected and is the only allowed reason.

### 9.2 Shared web component (owner E, used by D)

E creates `web/src/components/CallPlayer.tsx` first, with these exports and props, and keeps them stable:

```tsx
export function CallPlayer(props: {
  src: string;                      // play_url from the API
  canDownload: boolean;             // shows a download link to `${src}?download=1`
  durationSeconds?: number | null;
  compact?: boolean;
  seekTo?: number | null;           // jump here when it changes (used by transcript clicks)
  onTime?: (seconds: number) => void;
}): JSX.Element;                     // play/pause, timeline, elapsed and total time, speed 1, 1.25, 1.5, 2

export function CallAiPanel(props: {
  recordingId: number;
  leadId: number;
  canListen: boolean;               // transcript shown only when true
  onChanged?: () => void;
  onSeek?: (seconds: number) => void;
}): JSX.Element;                     // status line, Analyse button, summary, qualification, objections, transcript toggle,
                                     // suggested tasks and WhatsApp draft with Approve and Dismiss

export function callStatusLabel(type: string, status: string): string;   // "Incoming, answered", "Missed", ...
export function callLength(seconds?: number | null): string;             // "3m 12s"
```

`CallAiPanel` talks to section 5.4 only. When `GET /call-ai/status` says `ready: false` it shows `status.message` and no Analyse button. `CallHistory` becomes `export function CallHistory({ leadId }: { leadId: number })` and loads `GET /api/leads/:id/calls` itself; `LeadDetail` passes the id.

### 9.3 Admin page (owner D)

Route `calls` in `main.tsx`; `NAV` entry `{ to: '/calls', label: 'Calls', icon: <PhoneCall size={19} />, group: 'Admin', show: ({ can }) => can('calls.monitor') || can('recording.manage') }`.

| Tab | Endpoints | Notes |
| --- | --- | --- |
| Overview | `/call-monitor/overview` | 12 cards from the brief, calls by hour, storage. When `scope` is `crm_only`: a notice "Only calls started from the CRM are synced. To sync every call on company phones, change it in Settings, Calls and AI." |
| Employees | `/call-monitor/employees` | table from the brief, filters |
| Calls | `/phone-calls` | all filters, search, pagination |
| Recordings | `/call-recordings`, flag, delete, access log; `CallPlayer`, `CallAiPanel` | listen and download only when `can` says so |
| Review queue | `/phone-calls/queue`, link, dismiss, restore, `/call-ignored-numbers` | lead search uses the existing `GET /api/leads?q=`; "Create lead" uses the existing `POST /api/leads` then link |
| Phones | `/call-devices`, device actions, reports, `/call-app` | health, revoke, allow again, unlink, reassign, compatibility report with the 15 scenarios, app file upload and download link |
| Access | `/call-access` | listen, download, manage, monitor switches per role; link to the Permissions screen for one person |

Every button calls a real endpoint. A tab the person has no permission for is not shown.

---

## 10. Test plan

### 10.1 Automated, run here with `npx tsx --test`

| File | Owner | Cases |
| --- | --- | --- |
| `tests/call-recordings.test.ts` | A | all 6 existing tests pass unchanged (default scope is `crm_only`, requests without `v` answer as before) |
| `tests/call-module.test.ts` | A | number rules 1 to 9; scope `all`: incoming, outgoing, missed and rejected rows stored; the same batch sent twice stores nothing new; version 1 and version 2 time formats make one row; exact match; merged-number match; alternate match; two leads share an alternate number gives `ambiguous` and no lead; unknown number gives `unmatched`; Call-button match still wins and sets `call_id`; unmatched recording is accepted and parked; link moves it to the lead and audits; `remember` adds the alternate number and links the other calls; unlink; dismiss with ignore, and the next check for that number says `not_needed`; late match after a lead is created; parked playback needs both permissions and is audited; a manager sees only their team; masked numbers; overview and employee numbers against known rows; filters and pagination; heartbeat stored and shown; revoke blocks sign-in until allowed again; a second employee is refused with 409; reassign keeps the token and moves the name; calls before the hand-over stay with the first employee; policy save bumps the version and reaches `/policy`; `too_large`; `/compat` downgrades a claimed `compatible` with no test upload; test upload never shows in the queue; lead erase removes recordings, alternate numbers and scrubs call numbers; lead merge carries calls and alternate numbers; `calls.monitor` defaults; `/call-access` switches |
| `tests/call-ai.test.ts` | B | status with no key on a live-mode config says not ready with the right message; Claude key only says transcription unavailable; demo mode gives results marked simulated; with stubbed provider functions: full flow to `done`, columns filled, suggestions created, `ai_call` activity added, no lead field changed; transcript hidden without `recording.listen`; permission and lead-scope refusals; `off` mode 422; call over the limit 413; daily limit 429; temporary fault retried three times then failed; bad key fails at once; AMR refused with the plain message; approve task creates one task and cannot be approved twice; approve WhatsApp calls `sendText` once with the edited text and passes its 422 through; dismiss; settings validation; auto mode queues only filed recordings made after it was switched on |
| Whole suite | integrator | `npm test` and `npm run typecheck` and `npx vite build`, with the real output reported |

B's code takes its two provider calls (transcribe, analyse) through one replaceable object so tests can stub them without network access.

### 10.2 Android, on this laptop

`gradlew.bat assembleRelease` must finish and produce an APK. That proves it compiles, nothing more.

### 10.3 Only testable on real phones

| Item |
| --- |
| Whether each phone model's dialer saves recordings where another app can read them (Samsung Indian models expected yes; Poco M7 5G known no; the tested Galaxy Z Fold found none) |
| Where each dialer saves files, in what format, and how long after the call the file appears |
| Whether any target phone records in AMR (then transcription will not work for it) |
| Call-log reading on each maker's Android build, including rejected and missed types and dual-SIM `PHONE_ACCOUNT_ID` |
| Whether the call-log content trigger fires soon after a call, and what Doze and each maker's battery saver do to it |
| Background survival on Xiaomi, Oppo, Vivo, Realme (autostart and battery settings) |
| Restart, app restart, sign-out, permission removed, storage almost full, offline then online, Wi-Fi-only waiting, upload hours |
| The setup wizard end to end, and that the server's verdict matches what a person sees |
| The 15 scenarios in the compatibility report |
| Updating from the 1.0 pilot APK to 2.0 in place (needs the same signing key) |
| Battery use over a working day |
| Uploads from 10 phones behind one office Wi-Fi address against the per-address rate limit |

### 10.4 Only testable with real keys

| Item |
| --- |
| Gemini transcription of real call audio: accuracy in Indian English, Hindi, Marathi and mixed speech; speaker labels; timestamps |
| The Gemini request shapes (inline audio; Files API for large files) against the live service |
| The configured model names actually accepting audio |
| Claude and Gemini analysis quality and the schema holding on real transcripts |
| Real cost per call and the daily limit numbers |
| Sending an approved WhatsApp draft through the live WhatsApp connection |

### 10.5 Not in this version

Resumable (chunked) uploads; converting AMR audio; AI on Exotel office-line recordings; AI on parked recordings; editing the monitoring notice text; alerts for missed calls from leads.

---

## 11. Decisions the owner should confirm

| # | Decision | What this plan assumes |
| --- | --- | --- |
| 1 | Sync every call, or only calls started from the CRM | The server starts in "CRM calls only", exactly as today, so deploying changes nothing for the pilot phones. An admin switches to "all calls" in Settings, Calls and AI. From then every call on a company phone is listed and its recording uploaded. Employees see the notice in the app. |
| 2 | Who sees the Calls dashboard | Admin, Site Head, Sourcing Manager and Closing Manager, each for their own team. Listening stays admin-only until switched on. |
| 3 | AI mode | Starts as "manual": nothing is sent to an AI service until someone taps Analyse. |
| 4 | Recording announcement to customers | Not bypassed and not built. Add a line to the privacy notice and the call script; have a legal adviser confirm the wording. |
| 5 | Signing key for the phone app | Keep the pilot key for 2.0 so pilot phones update in place; create a proper release key before buying more phones. |
| 6 | Going live | Take a backup, then press Redeploy in Coolify. A push alone does not deploy. Needs the owner's approval. |

---

## 12. Server core as built (owner A, 29 November 2026)

Everything in sections 3, 4, 5.1, 5.2, 5.3 and 7 is built to the contract above. This section lists every place where the built server differs from, or adds to, what is written there. Where this section and an earlier one disagree, this section is what the server does.

### 12.1 Where things live

| Item | File |
| --- | --- |
| Tables and columns (3.1, 3.2) | `server/db.ts`, one block after the KYC columns |
| Policy, number rules, matching, ingest, link, unlink, dismiss, re-match, lead erase | `server/services/phoneCalls.ts` |
| Encrypted storage, parked recordings, moving a file between "parked" and "on a lead", retention | `server/services/recordings.ts` |
| Phone app routes, listening, flagging, access log, phones (switch off, allow, unlink, reassign) | `server/routes/callSync.ts` |
| Overview, employees, call list, review queue, recordings list, reports, `/call-settings`, `/call-access`, ignore list, phone app file, lead call history, lead other numbers | `server/routes/callMonitor.ts` |
| `/call-settings` | in `callMonitor.ts`, not in `server/routes/admin.ts`. `admin.ts` is not touched; its existing general settings route still reads and writes the same `recording_retention_days` key. |

One file outside A's list had to change: `tests/roles.test.ts` (4 lines). Its three migration tests compare whole saved role sets, and the new `calls.monitor` permission (version 6 in `ADDED_ACTIONS`) is now part of the manager sets. The tests leave that one permission out of their comparison, the same way they already leave out the version 5 ones; the version 6 roll-out has its own test in `tests/call-module.test.ts`.

### 12.2 Differences from the contract

| # | Where | Contract said | Built |
| --- | --- | --- | --- |
| 1 | `CallItem.direction`, `CallRow.direction` | `incoming` or `outgoing` | Can also be `unknown`: a call known only from a recording file, until its call-list row arrives and fills it in. `type` and `status` are `unknown` at the same time. |
| 2 | `CallRow` | fields listed in 5.3 | Also carries `key` (`p<id>`), `call_id` and `dismiss_reason`. When `lead_hidden` is true the number is masked and `note` and `tags` are empty, whatever the person's role. |
| 3 | Filter `F`, default dates | today in India on every monitor endpoint | Today in India on `/call-monitor/overview`, `/call-monitor/employees` and `/phone-calls`. **All dates** on `/phone-calls/queue` and `/call-recordings` when `from` and `to` are not sent, so old waiting calls never drop out of view. |
| 4 | Filter `F`, date format | UTC ISO | Also accepts a plain day `YYYY-MM-DD`, read as that day in India (`to` includes the whole day). `to` is exclusive for exact times. Empty query values (`type=`) mean "no filter". `/phone-calls` also returns `range`. |
| 5 | Filter `q` | number, lead name or employee name | A person whose role hides phone numbers cannot search by number. Lead names are searched only among leads the person can see. |
| 6 | Filter `status=not_answered` | not defined | Every call with `answered = 0` (missed, rejected, unanswered). The overview card `not_answered` stays "outgoing, not answered" as defined. |
| 7 | `POST /call-sync/calls`, bad time | 400 | 400 only when a time cannot be read at all. A call dated before 2000 or more than a day ahead (a phone whose clock was wrong) is left out and counted in `ignored`, so one bad row cannot block the phone's sync for good. `last_call_ms` never runs ahead of the server clock. |
| 8 | `POST /call-sync/recordings/check`, `not_needed` | CRM-only with no match; ignored number; dismissed call | Also when a recording of that call was already deleted in the CRM (by a person, by retention or by a lead erase), so a reinstalled app cannot bring it back. `too_large` and `storage_full` are answered only to `v: 2` requests and only when `size` was sent. |
| 9 | `POST /call-sync/recordings`, 422 | two messages | Four: the two in 5.1, plus `This call was set aside as not a customer call.` and `A recording of this call was deleted in the CRM.` |
| 10 | `verified` | server hashed the stored bytes | The file is written, read back, decrypted and hashed before the answer. If that fails the file is removed and the answer is 500 `The recording could not be saved safely. It will be sent again.` |
| 11 | `GET /call-sync/status` | `uploaded_today`, `uploaded_total` keep their meaning | They now also count recordings waiting in review (not test files). `uploaded_today` still uses the UTC day, as version 1 did; `calls_today` and the heartbeat's `today` use the Indian day. |
| 12 | `POST /call-sync/compat` verdict | `partial` = calls arrive, no test recording | Also `partial` when the test recording arrived but no call list did. "Calls arrive" means a stored call from this phone in the last 60 minutes **or** a call list accepted in the last 60 minutes (in "CRM calls only" mode most calls are not stored, so the second test is the one that counts). |
| 13 | `POST /call-devices/:id/reassign` | two 400 messages | A third: `This phone is not signed in. Ask the new person to sign in on it instead.` (there is no live token to hand over). The new person must be someone the caller may manage. The new row starts with `notice_ack_at` empty, so the new employee sees the notice. |
| 14 | `POST /call-devices/:id/enable` | only from `disabled` | 400 `This phone is not switched off.` for any other state. |
| 15 | Phone actions and lists | permission only | Every phone route also checks that the phone's employee is on the caller's team (404 `Phone not found.` otherwise). `GET /call-devices/:id` lists reports from every row of the same physical phone. |
| 16 | `PUT /call-access/role/:role` | `user.manage` | Also 403 `You cannot change call access for your own role. Ask an admin.` for a non-admin changing their own role. Nothing is saved or audited when the body changes nothing. |
| 17 | `GET /call-ignored-numbers` | `phone, note, created_by_name, created_at` | Each number also has `key` (`id-<n>`). `DELETE /call-ignored-numbers/:phone` takes the number or that key (so a masked number can still be removed), and answers 404 `That number is not on the ignore list.` Removing a number puts its waiting calls back in the queue. |
| 18 | `DELETE /call-recordings/:id`, flag, unflag, access log | `recording.manage` | For non-admins the recording's lead must also be one they can see (404 otherwise). Admins can still remove recordings of deleted leads. |
| 19 | `PUT /call-settings`, `upload_hours` | `start` 0-23, `end` 1-24 | `end` must be after `start` (400 `The upload hours must end after they start.`). Overnight windows are not offered. The version goes up only when a policy value really changed. |
| 20 | Overview cards `flagged`, `devices_*`, `uploads_*` | `uploads_*` not date-filtered | `flagged`, `devices_total`, `devices_offline` are not date-filtered either: they show how things stand now. Dismissed calls are left out of every card and of the employee table. |
| 21 | Employee table | not said who is listed | Active people on the caller's team who hold an active company phone, plus anyone with a call in the period. |
| 22 | Scenario evidence | first six scenarios | "Short" means an answered call under 30 seconds; "long" means 10 minutes or more. Rows count from the second the report was made. |
| 23 | Timeline (4.8) | one `phone_call` line | Its time is the call's start, not the moment of sync. A call of unknown direction gets its line only once the call list fills it in. Unlinking or moving a call adds a `note` line on the lead it left (`A call was taken off this lead` / `A call was moved to another lead`); the old line stays. |
| 24 | `linkCall` (4.5) | | Linking a set-aside call also restores it. With `remember`, every waiting call from that number follows, whoever made it. Moving a call from one lead to another keeps its recording's id and removes that recording's AI rows. |
| 25 | `unlinkCall` | `recording.manage` | The caller must also be able to see the lead the call is on. |
| 26 | `rematchUnmatched` (4.4) | unmatched calls only | As written. Ambiguous calls are never matched automatically, even if one of the two leads later loses the number: a person chooses. |
| 27 | `eraseLeadCalls` (3.5) | scrub number | Also clears `match_candidates`. A call re-sent by the phone after the erase is recognised (same phone, second, type and length) and is not stored again, so the erased number does not come back. |
| 28 | Retention (3.5) | test files removed after 7 days | Runs once a day even when retention is 0. Parked files follow the same retention days as filed ones. The audit line says how many of each went. |
| 29 | Audit actions | those named in section 5 | Also `callsync.login_refused`, `callsync.logout`, `callsync.compat`, `callsync.report_update`, `call.note`, `call.restore`. |
| 30 | Lead `CallItem.recording_status` | `none, pending, uploaded, deleted, office_line` | As listed. A matched call whose file is somehow still parked shows `pending`. Version 1 recordings (filed by Call-button record, no phone call row) appear on the `c<id>` item, or on the `p<id>` item once the phone reports that call. |

### 12.3 Notes for the other engineers

| For | Note |
| --- | --- |
| B (AI) | `call_ai` and `call_ai_suggestions` exist as in 3.2. Deleting a recording, unlinking a call or erasing a lead removes the AI rows (cascade, plus explicit deletes). `readRecording`, `sampleRecording`, `audioType`, `fingerprint` keep their signatures. The three markers are in place: `CALL-AI-IMPORT` and `CALL-AI-MOUNT` in `server/app.ts`, `CALL-AI-TICK` in `server/services/scheduler.ts`. `sampleRecording()` has only about 200 variants, so two samples can be the same file; tests that store several should change a few bytes. |
| C (Android) | Send `v: 2` in every JSON body and as `v=2` in the upload query. Without it the server gives the version 1 answers. `upload_hours` always has `start < end`. A phone that is switched off answers 401 on every call and 403 at sign-in. After a reassign the same token works and `/heartbeat` returns the new `user.name`. Rate limit: 600 requests a minute for each network address across `/api/call-sync`. |
| D (admin screens) | Send `from` and `to` on the overview, employees and call list (or leave them out for today). The queue and the recordings list show all dates unless you send them. Use `numbers[].key` to remove an ignored number. Parked rows and `recording` objects with `parked: true` come back only for people with `recording.manage`. |
| E (lead profile) | `GET /api/leads/:id/calls` is as in 5.2, with `direction` possibly `unknown` (row 1 above). `ai.objections` is an array of the keys in `CALL_OBJECTIONS`. The transcript is never in this response; `has_transcript` says whether one exists. |

### 12.4 What was run, and what was not

Run on this laptop on 29 November 2026 (Node 26.13.0):

| Command | Result |
| --- | --- |
| `npx tsc --noEmit` | no errors |
| `npx tsx --test tests/call-module.test.ts` | 32 tests, 32 pass |
| `npx tsx --test tests/call-recordings.test.ts` | 9 tests, 9 pass (the bodies of the 6 version 1 tests are unchanged; 3 tests were added) |
| `npm test` | 363 tests, 363 pass |
| Today's `server/db.ts` opened on a database built by the version 1 code (`git show HEAD:server/db.ts`) holding one phone and one recording | Both rows kept. The phone got `phone_uid` = its `device_key` and `assigned_at` = its `registered_at`. `call_devices` went from 14 to 40 columns, `call_recordings` from 15 to 19. Integrity check ok, no broken foreign keys. A second start changed nothing. |
| Today's `server/db.ts` opened on a copy of this laptop's own development database (12 leads, 8 users; the copy was deleted afterwards) | 43 tables became 60, no existing table's row count changed, integrity check ok, a second start changed nothing. |

Not run or not testable here: any real phone or real APK against these routes; real recordings from a phone's dialer (tests use a generated WAV tone); files near the 60 MB limit; many phones at once behind one address; the daily retention job and the 10-minute re-match from the real scheduler clock (the functions were called directly); free disk space reporting on the Linux server (`statfsSync` was exercised on Windows only); the upgrade of the live database itself (take the backup first, as section 11 says); B's AI code, C's app and D's and E's screens against these endpoints; `npx vite build`.

---

## 13. AI as built (owner B, 29 November 2026)

Sections 5.4 and 6 are built as written, in `server/services/callAi.ts` (settings, status, the two provider calls, the queue) and `server/routes/callAi.ts` (the endpoints and the approval step), with tests in `tests/call-ai.test.ts`. The three markers in `server/app.ts` and `server/services/scheduler.ts` are now real lines. No table, column, permission or npm package was added. Where this section and sections 5.4 or 6 disagree, this section is what the server does.

### 13.1 Differences from the contract

| # | Where | Contract said | Built |
| --- | --- | --- | --- |
| 1 | `Status.ready` | not defined for mode `off` | `false` when no key is set **or** when mode is `off`. `transcription.available` says whether a key is set. `message` is then `AI call analysis is switched off in Settings.` |
| 2 | `Status.message` | four examples | Also `AI is ready. New call recordings are analysed automatically.` (mode `auto`) and the daily-limit sentence once today's limit is reached (`ready` stays `true`; Analyse then answers 429). |
| 3 | `CallAi` | fields in 5.4 | Also `next_attempt_at`: the time of the next try while a job waits after a temporary fault, else `null`. `error` then holds the reason for the wait. |
| 4 | `CallAi.analysis` | sent to anyone who may work the lead | For people without `recording.listen` each objection's `quote` is `''`, because it is the customer's own words from the transcript. |
| 5 | Analyse and Transcribe, 409 | two messages | A third: `This call already has a transcript.` (Transcribe on a call that has one, without `force`). Analyse on a transcript-only job needs no `force` and reads the stored transcript. A `failed` or `skipped` job can be started again without `force`. |
| 6 | Analyse and Transcribe, 413 | one message | Also `This call's length is not known and its file is too large for AI.` (no length on the recording or the call, and the file is 12 MB or more). |
| 7 | Analyse and Transcribe, 503 | the Gemini sentence | With only a Claude key: `Only a Claude key is set. Claude cannot listen to audio, so add a Gemini key for transcription.` |
| 8 | Lead not visible | 404 | 404 `Recording not found.` on the recording routes and 404 `Suggestion not found.` on the suggestion routes, so ids cannot be probed. A view-only role gets 403. |
| 9 | `GET /call-ai/jobs` | all jobs | Only jobs on leads the person may see. |
| 10 | Approve a task | `type` and `due_at` required | Each field may be left out; the AI's own suggestion is then used. With no time from either, 400 `Choose a date and time.` `due_at` is UTC, `YYYY-MM-DD HH:MM[:SS]`, with a space or a `T`. |
| 11 | Approve a WhatsApp draft | calls `sendText` | The suggestion is marked approved first, so two taps cannot send twice, and is put back to `suggested` if `sendText` refuses (the 422 is passed on). |
| 12 | Retries (6.5) | "up to 3 attempts" | One first try and up to three more, after 2, 10 and 60 minutes: the fourth fault in a row fails the job. `attempts` counts tries that reached an AI service; a format refused before sending (AMR) fails with `attempts` 0. |
| 13 | Queue (6.5) | not said | A person's Analyse goes before the automatic queue. In mode `off` waiting jobs stay queued. If the key is removed while jobs wait, they fail with the "not set up" sentence. |
| 14 | Daily limit (6.6) | sum of today's jobs | Counts jobs whose audio was sent today (India time). Skipped jobs, and analysing a stored transcript again, do not count. Refused once the limit is reached, not before. |
| 15 | Automatic mode (6.5) | oldest filed recording after the switch | "After the switch" compares the recording's own `created_at`, which a parked recording keeps when it is later linked. Sample (simulated) recordings are skipped on a live system. |
| 16 | Transcript (6.3) | fixed labels | A speaker label outside the list becomes `unknown`, a language outside the list becomes `other`, times are rounded to whole seconds, empty segments are dropped. Anything else out of shape fails the job. |
| 17 | Audit | three actions | Also `call_ai.analyse`, `call_ai.transcribe` (a recording was sent to AI) and `recording.transcript_read` (at most one line for each person and recording every ten minutes). |
| 18 | Large files (6.2) | Files API, to be confirmed | Built from Google's documentation as fetched on 29 November 2026: resumable upload to `/upload/v1beta/files`, `fileData {mimeType, fileUri}` in the request, `DELETE /v1beta/files/<id>` afterwards. Parts are sent as `inlineData {mimeType, data}`. The upload address Google returns is used only if it is on Google's own host. |
| 19 | Analysis through `generate()` | reuse `llm.ts` | Done, `llm.ts` unchanged. `llm.ts` reports every failure as one kind of error, so "temporary" is worked out from its status and wording. One known gap: an unreadable Claude answer is reported by `llm.ts` as "Claude could not be reached." and is therefore tried again instead of failing at once. |

### 13.2 What was run, and what was not

| Command | Result |
| --- | --- |
| `npx tsc --noEmit` | no errors |
| `npx tsx --test tests/call-ai.test.ts` | 18 tests, 18 pass |
| `npm test` | 381 tests, 381 pass |

Every AI request in the tests is answered by the test file itself. Not run: any real Gemini or Claude key; real call audio (the tests use a generated tone); the Files API path against Google; whether the configured Gemini model accepts audio; real cost; an approved WhatsApp draft through the live WhatsApp connection; the queue under the real scheduler clock (`callAiTick()` was called directly).

---

## 14. Screens and phone app as built, and what the review found (29 November 2026)

Sections 8 and 9 are built as written except for the rows below. Where this section and section 8 or 9 disagree, this section is what the code does. Full status: `docs/CALL-MODULE-STATUS.md`.

### 14.1 Admin screens (owner D): differences from 9.3

| # | Plan said | Built |
| --- | --- | --- |
| 1 | Seven tabs, one of them Employees | Six tabs: Overview, Calls, Recordings, Review queue, Phones, Access. The employee table is inside Overview. |
| 2 | One file `web/src/pages/Calls.tsx` | A shell in `Calls.tsx` and one file per tab under `web/src/pages/calls/` (`shared.tsx`, `Overview.tsx`, `CallList.tsx`, `Recordings.tsx`, `Player.tsx`, `Queue.tsx`, `Dialogs.tsx`, `Phones.tsx`, `Access.tsx`). |
| 3 | Recordings tab uses `CallPlayer` | It uses its own sticky player (`calls/Player.tsx`) with back and forward 10 seconds, which keeps playing across tabs. It embeds E's `CallAiPanel` for the summary and transcript. |
| 4 | "Create lead" opens the existing lead form | `Dialogs.tsx` has the same fields and posts to the same `POST /api/leads` with `wa_opt_in: false`, then calls link. The existing modal lives in `Leads.tsx`, which D may not edit. |
| 5 | Dates sent as UTC times | Sent as plain India days (`YYYY-MM-DD`). "All time" on Overview and Calls is sent as `from=2000-01-01`, because those endpoints default to today. |
| 6 | Every endpoint in 5.3 has a screen | Not wired: `notes` on `PATCH /call-device-reports/:id`, `GET /call-devices/:id/reports` (the detail endpoint already returns reports), a filter for one phone, the candidate `why` field, `GET /call-ai/jobs`. |

### 14.2 Lead profile (owner E): differences from 9.2

| # | Plan said | Built |
| --- | --- | --- |
| 1 | `CallHistory({ leadId })` | Also takes `numbersHidden?: boolean`, so "Add number" is hidden for roles the server would refuse. |
| 2 | Exports listed in 9.2 | `CallPlayer.tsx` also exports `qualificationLabel`, `qualificationTone`, `objectionLabel`. |
| 3 | Call details inline | They open in a dialog, so the transcript and AI panel have room. |
| 4 | Search | Done in the browser over the calls on the page shown (100 per page); `GET /leads/:id/calls` has no `q`. |
| 5 | Retention on the new Settings tab | It is on both the Rules tab (unchanged) and the new "Calls and AI" tab. Both write `recording_retention_days`. |

### 14.3 Phone app (owner C): differences from section 8

| # | Plan said | Built |
| --- | --- | --- |
| 1 | `FOREGROUND_SERVICE` "not added" | Removed from the merged manifest (`tools:node="remove"`); version 1.0 carried it through the background job library. |
| 2 | Upload retries by WorkManager's exponential backoff | The queue's own timing (1, 5, 15, 60, 180 minutes, then every 6 hours for about 7 days), with a second delayed job `callsync-upload-later`. A follow-up job `callsync-followup` does the "look again in 2 minutes" passes. |
| 3 | No new libraries | `androidx.documentfile` dropped. JUnit 4.13.2 added for tests only; it is not in the APK. |
| 4 | Wizard text for "no recording" | "either auto-record is not switched on, or its Phone app keeps recordings private", because the app cannot tell which. |
| 5 | Result words | The server's `partial` is shown as "Calls only. Recordings NOT compatible". A built-in warning for Poco M7 5G appears before the test; its model code is from public sources and unverified. |
| 6 | | Extra safeguards: redirects are never followed; a file removed from the phone becomes "not uploaded" rather than a failure; a 400 on upload makes the app work out the fingerprint again. |

### 14.4 Review findings

| # | Where | Finding | State |
| --- | --- | --- | --- |
| 1 | `server/services/phoneCalls.ts`, `resolveCallForRecording`, step 2 (line 393) | In scope `crm_only`, when the request carries a paired `call` that was not kept and has no top-level `number`, the nearest Call-button call within 180 seconds takes the recording. A recording of another call (hidden-number caller, or a client that leaves `number` out) is then filed on that lead. Reproduced on a throwaway server: check answered `wanted`, upload answered 201. The shipped app sends `number` whenever the call has one. | **Open.** Suggested: when `meta.call` was sent and step 1 kept no row in `crm_only`, return `null`; in step 2 use `meta.number ?? meta.call?.number`. Add a test. |
| 2 | `web/src/pages/calls/Player.tsx`, `ACCESS_WORDS` | "Who listened" shows raw action codes for `call_ai.analyse`, `call_ai.transcribe` and `recording.transcript_read`. | Open. Wording only. |
| 3 | Compatibility report | No field for battery impact or background reliability (brief, compatibility module); the report's `notes` cannot be edited on the web. | Open. |
| 4 | `POST /call-app/apk` | Needs `recording.manage` and checks only the ZIP header and a higher version code. Whoever holds that permission can replace the file every phone downloads. | Open. Keep the permission with admins. |
| 5 | Branch | Nothing is committed. `main` is what deploys. The branch also carries the unfinished design commit `0decd4d`. | Owner decision. |

### 14.5 What the review ran

| Command | Result |
| --- | --- |
| `npx tsc --noEmit` | exit 0 |
| `npm test` | 381 tests, 381 pass |
| `npx tsx --test tests/call-module.test.ts tests/call-recordings.test.ts tests/call-ai.test.ts` | 59 tests, 59 pass |
| `npx vite build` into a scratch folder | built, exit 0 |
| Phone app (read only, not rebuilt) | build log ends `BUILD SUCCESSFUL`; build source identical to `callsync/app/src`; 12 unit tests, 0 failures; APK SHA-256 `a5d222391381515d2f1eb92fd4ea8d0b5adb0857060abc1047ec02726fef2404`; `versionCode 2`; no record-audio, phone-state, all-files or foreground-service permission |

Not run by the review: the Android build itself, any browser session, any real phone, any real AI key, the live server.

## 15. Changes from the reviews and the final pass (29 November 2026)

The findings in 14.4 are closed as follows: 1 fixed, 2 fixed (web review), 3 fixed, 4 left open (keep the permission with admins), 5 is an owner decision. The full list, with what is still open, is in `docs/CALL-MODULE-STATUS.md` section 4.

### 15.1 Phone app routes (`/api/call-sync`)

| Route | Change |
| --- | --- |
| `POST /recordings` | The file's details may come in the header `X-Call-Meta`, written like a query string (`sha256=...&started_ms=...&number=...`). Header values win over the address. App 2.0 sends only `?v=2` in the address, so numbers and file names stay out of access logs. Version 1 phones still send everything in the address. A header over 8,000 characters is refused with 400. |
| `POST /recordings` | The same bytes already stored from another physical phone: `200 { id: 0, duplicate: true, parked: false, match_status: null, phone_call_id: null }`. Nothing about the other phone's call is told. |
| `POST /recordings/check` | Another phone's set-up test file is answered `duplicate`, never `wanted`. |
| `POST /calls`, `POST /recordings`, `POST /compat` | 429 past the daily limit for one phone: 5,000 calls, 500 recordings, 20 test files, 30 set-up reports. |
| `POST /calls` | A call older than 90 days (`MAX_CALL_AGE_DAYS`) is counted in `ignored` and not stored, like a call with a wrong clock. |
| `resolveCallForRecording` | Scope `crm_only`: when the request names a paired `call` and that call is not kept, the answer is "not wanted" at once (steps 2 to 4 do not run). Step 2 uses `number`, or else `call.number`. |
| Refusal text | In scope `all`, a recording whose call is not kept answers `This recording is from too long ago, or the clock on the phone was wrong when it was made.` |
| Device token | An admin's password reset (`POST /users/:id/reset-password`) and a person's own password change (`POST /auth/password`) set that person's active phones to `signed_out` with a dead token. |

### 15.2 Web routes (`/api`)

| Route | Change |
| --- | --- |
| `GET /call-recordings/:id/play` | Every request for the whole file or from its start is logged. A later part is logged unless the same person has a logged listen of that recording in the last 30 minutes. |
| Play and flag on a hidden lead | Answer `404 Recording not found.`, the same as a missing recording. |
| `GET /call-recordings` | For roles in `mask_phone_roles`: `original_filename` has runs of 7 or more digits replaced, and `q` with 3 or more digits does not search file names. |
| `GET /call-devices`, `GET /call-devices/:id`, `GET /call-devices/:id/reports` | For those roles: failure file names, the last error, check details and report notes have long runs of digits replaced. |
| `PATCH /call-device-reports/:id` | Also takes `battery_impact` and `background_reliability` (each up to 300 characters). Reports return both. New columns on `call_device_reports` (additive). A role with hidden numbers cannot overwrite notes that hold a number (403). |
| `GET /call-ignored-numbers`, `DELETE /call-ignored-numbers/:phone` | Limited to numbers added by this person's own team (`created_by` in their call scope). Another team's number answers 404. |
| `POST /call-devices/:id/reassign` | A target outside the manager's team: `400 You can only give a phone to someone on your own team.` After a reassign the app pauses sync until the new person taps "I understand" (Android review, fix 4). |
| `GET /call-app/download` | A request that accepts `text/html` and has no session gets a `401` HTML page ("Sign in first"). Mounted in `server/app.ts` before `requireAuth`. Everything else is unchanged. |
| `POST /call-ai/recordings/:id/analyse`, `/transcribe` | `429 This call has already been sent to AI 5 times today. Try again tomorrow.` Each resend of the audio counts toward the daily minutes (`call_ai.spent_seconds`). Automatic mode writes a `call_ai.auto` audit line. |
| `POST /call-ai/suggestions/:id/approve` (message) | The answer has `simulated: true|false`, from the stored WhatsApp message. |
| AI messages | "Settings, Connections" is now "Settings, Integrations". |

### 15.3 Phone app

| Area | Change |
| --- | --- |
| Android review | 19 fixes; the two that change agreed behaviour are the pause after a reassign (above) and dropping the bare `sound_recorder` folder hint from 8.7. |
| `Api.upload` | Sends the details in `X-Call-Meta`; the address is `/api/call-sync/recordings?v=2`. |
| Sign-in | The two-factor box takes letters and digits, so a recovery code can be typed. |
| Build | Rebuilt in the final pass: `BUILD SUCCESSFUL`, 13 unit tests, 0 failures. APK SHA-256 `793729e8e3cfafad6f376569a13a6b41791b33ea57e4bb4ec4cbef53bc263b5f`, 5,609,950 bytes, `versionCode 2`, same signing certificate and permission list as before. |

### 15.4 What the final pass ran

| Command | Result |
| --- | --- |
| `npx tsc --noEmit` | exit 0 |
| `npx vite build` | built, exit 0 |
| `npm test` | 397 tests, 397 pass |
| The new tests with the fixes taken out | 7 of them fail, as they should |
| An older database copy opened twice by the new code | the two new columns added, rows kept, integrity ok |
| `gradlew.bat clean testReleaseUnitTest assembleRelease` | `BUILD SUCCESSFUL in 21s` |

Not run: any real phone or emulator, any real AI key, the live server.
