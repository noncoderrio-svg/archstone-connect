import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import { DatabaseSync, type SQLInputValue } from 'node:sqlite';
import { config } from './config.ts';

if (config.dbPath !== ':memory:') mkdirSync(dirname(config.dbPath), { recursive: true });

export const db = new DatabaseSync(config.dbPath);
db.exec('PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON; PRAGMA busy_timeout = 5000;');

db.exec(`
CREATE TABLE IF NOT EXISTS users (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  email TEXT NOT NULL UNIQUE COLLATE NOCASE,
  phone TEXT,
  role TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'active',
  password_hash TEXT NOT NULL,
  must_change_password INTEGER NOT NULL DEFAULT 1,
  last_login_at TEXT,
  last_assigned_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS sessions (
  token_hash TEXT PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  expires_at TEXT NOT NULL,
  ip TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS projects (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL UNIQUE,
  location TEXT NOT NULL DEFAULT '',
  configuration TEXT NOT NULL DEFAULT '',
  type TEXT NOT NULL DEFAULT 'Residential',
  price_from_lakhs REAL,
  rera_number TEXT NOT NULL DEFAULT '',
  brochure_url TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'ongoing',
  verify_note TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS user_projects (
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  project_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  PRIMARY KEY (user_id, project_id)
);
CREATE TABLE IF NOT EXISTS leads (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  phone TEXT NOT NULL UNIQUE,
  email TEXT NOT NULL DEFAULT '',
  source TEXT NOT NULL DEFAULT 'Manual',
  stage TEXT NOT NULL DEFAULT 'Not Contacted',
  project_id INTEGER REFERENCES projects(id),
  configuration TEXT NOT NULL DEFAULT '',
  budget_lakhs REAL,
  preferred_location TEXT NOT NULL DEFAULT '',
  timeline TEXT NOT NULL DEFAULT '',
  owner_id INTEGER REFERENCES users(id),
  presales_id INTEGER REFERENCES users(id),
  score INTEGER NOT NULL DEFAULT 0,
  temperature TEXT NOT NULL DEFAULT 'Cold',
  score_reason TEXT NOT NULL DEFAULT '',
  labels TEXT NOT NULL DEFAULT '[]',
  notes TEXT NOT NULL DEFAULT '',
  lost_reason TEXT NOT NULL DEFAULT '',
  utm_source TEXT NOT NULL DEFAULT '',
  utm_campaign TEXT NOT NULL DEFAULT '',
  wa_opt_in INTEGER NOT NULL DEFAULT 0,
  wa_opt_in_source TEXT NOT NULL DEFAULT '',
  wa_opt_in_at TEXT,
  wa_opted_out_at TEXT,
  do_not_contact INTEGER NOT NULL DEFAULT 0,
  last_inbound_at TEXT,
  last_message_at TEXT,
  unread_count INTEGER NOT NULL DEFAULT 0,
  first_response_at TEXT,
  sla_alerted INTEGER NOT NULL DEFAULT 0,
  last_activity_at TEXT NOT NULL DEFAULT (datetime('now')),
  deleted_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_leads_owner ON leads(owner_id);
CREATE INDEX IF NOT EXISTS idx_leads_presales ON leads(presales_id);
CREATE INDEX IF NOT EXISTS idx_leads_stage ON leads(stage);
CREATE INDEX IF NOT EXISTS idx_leads_project ON leads(project_id);
CREATE TABLE IF NOT EXISTS activities (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  type TEXT NOT NULL,
  title TEXT NOT NULL,
  body TEXT NOT NULL DEFAULT '',
  actor_id INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_activities_lead ON activities(lead_id);
CREATE TABLE IF NOT EXISTS tasks (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  owner_id INTEGER NOT NULL REFERENCES users(id),
  type TEXT NOT NULL DEFAULT 'Call',
  due_at TEXT NOT NULL,
  notes TEXT NOT NULL DEFAULT '',
  completed_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_tasks_owner ON tasks(owner_id, completed_at);
CREATE TABLE IF NOT EXISTS units (
  id INTEGER PRIMARY KEY,
  project_id INTEGER NOT NULL REFERENCES projects(id),
  tower TEXT NOT NULL DEFAULT 'A',
  floor INTEGER NOT NULL,
  number TEXT NOT NULL,
  configuration TEXT NOT NULL DEFAULT '',
  carpet_sqft REAL,
  price_lakhs REAL,
  status TEXT NOT NULL DEFAULT 'Available',
  held_by INTEGER REFERENCES users(id),
  hold_until TEXT,
  lead_id INTEGER REFERENCES leads(id),
  UNIQUE (project_id, tower, number)
);
CREATE TABLE IF NOT EXISTS approvals (
  id INTEGER PRIMARY KEY,
  type TEXT NOT NULL,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  unit_id INTEGER REFERENCES units(id),
  amount_lakhs REAL,
  discount_percent REAL,
  note TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'pending',
  requested_by INTEGER NOT NULL REFERENCES users(id),
  reviewed_by INTEGER REFERENCES users(id),
  reviewed_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS site_visits (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  project_id INTEGER NOT NULL REFERENCES projects(id),
  host_id INTEGER REFERENCES users(id),
  scheduled_at TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'Scheduled',
  otp TEXT NOT NULL,
  pickup INTEGER NOT NULL DEFAULT 0,
  rating INTEGER,
  feedback TEXT NOT NULL DEFAULT '',
  checked_in_at TEXT,
  reminder_sent INTEGER NOT NULL DEFAULT 0,
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS wa_templates (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL UNIQUE,
  category TEXT NOT NULL DEFAULT 'MARKETING',
  language TEXT NOT NULL DEFAULT 'en',
  body TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'draft',
  reject_reason TEXT NOT NULL DEFAULT '',
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS wa_campaigns (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  template_id INTEGER NOT NULL REFERENCES wa_templates(id),
  project_id INTEGER REFERENCES projects(id),
  segment TEXT NOT NULL DEFAULT '{}',
  status TEXT NOT NULL DEFAULT 'draft',
  scheduled_at TEXT,
  created_by INTEGER REFERENCES users(id),
  approved_by INTEGER REFERENCES users(id),
  sent_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS wa_messages (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  direction TEXT NOT NULL,
  body TEXT NOT NULL,
  template_id INTEGER REFERENCES wa_templates(id),
  campaign_id INTEGER REFERENCES wa_campaigns(id),
  status TEXT NOT NULL,
  wa_id TEXT UNIQUE,
  error TEXT NOT NULL DEFAULT '',
  simulated INTEGER NOT NULL DEFAULT 0,
  actor_id INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_wa_lead ON wa_messages(lead_id);
CREATE INDEX IF NOT EXISTS idx_wa_status ON wa_messages(status);
CREATE UNIQUE INDEX IF NOT EXISTS idx_wa_campaign_once ON wa_messages(campaign_id, lead_id) WHERE campaign_id IS NOT NULL;
CREATE TABLE IF NOT EXISTS automations (
  key TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  description TEXT NOT NULL,
  enabled INTEGER NOT NULL DEFAULT 1,
  template_id INTEGER REFERENCES wa_templates(id)
);
CREATE TABLE IF NOT EXISTS ad_spend (
  id INTEGER PRIMARY KEY,
  source TEXT NOT NULL,
  project_id INTEGER REFERENCES projects(id),
  spend_date TEXT NOT NULL,
  amount_inr REAL NOT NULL,
  created_by INTEGER REFERENCES users(id)
);
CREATE TABLE IF NOT EXISTS notifications (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  body TEXT NOT NULL DEFAULT '',
  link TEXT NOT NULL DEFAULT '',
  read_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_notifications_user ON notifications(user_id, read_at);
CREATE TABLE IF NOT EXISTS audit_log (
  id INTEGER PRIMARY KEY,
  actor_id INTEGER,
  action TEXT NOT NULL,
  entity TEXT NOT NULL DEFAULT '',
  entity_id TEXT NOT NULL DEFAULT '',
  detail TEXT NOT NULL DEFAULT '',
  ip TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS calls (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  user_id INTEGER NOT NULL REFERENCES users(id),
  provider_id TEXT UNIQUE,
  status TEXT NOT NULL DEFAULT 'dialling',
  duration_seconds INTEGER,
  recording_url TEXT NOT NULL DEFAULT '',
  simulated INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS documents (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  type TEXT NOT NULL,
  filename TEXT NOT NULL,
  mime TEXT NOT NULL,
  size INTEGER NOT NULL,
  storage_name TEXT NOT NULL UNIQUE,
  status TEXT NOT NULL DEFAULT 'pending',
  uploaded_by INTEGER REFERENCES users(id),
  verified_by INTEGER REFERENCES users(id),
  drive_file_id TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS partners (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  firm TEXT NOT NULL DEFAULT '',
  phone TEXT NOT NULL DEFAULT '',
  email TEXT NOT NULL DEFAULT '',
  rera_agent_number TEXT NOT NULL DEFAULT '',
  commission_percent REAL NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'active',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS bookings (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  unit_id INTEGER NOT NULL REFERENCES units(id),
  approval_id INTEGER REFERENCES approvals(id),
  amount_lakhs REAL NOT NULL,
  discount_percent REAL NOT NULL DEFAULT 0,
  handover_status TEXT NOT NULL DEFAULT 'Booking',
  status TEXT NOT NULL DEFAULT 'active',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS payments (
  id INTEGER PRIMARY KEY,
  booking_id INTEGER NOT NULL REFERENCES bookings(id),
  label TEXT NOT NULL,
  due_date TEXT NOT NULL,
  amount_lakhs REAL NOT NULL,
  paid_at TEXT,
  reference TEXT NOT NULL DEFAULT '',
  receipt_number TEXT UNIQUE,
  reminded INTEGER NOT NULL DEFAULT 0,
  recorded_by INTEGER REFERENCES users(id)
);
CREATE TABLE IF NOT EXISTS commissions (
  id INTEGER PRIMARY KEY,
  partner_id INTEGER NOT NULL REFERENCES partners(id),
  booking_id INTEGER NOT NULL UNIQUE REFERENCES bookings(id),
  percent REAL NOT NULL,
  amount_lakhs REAL NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS redevelopment (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  scheme TEXT NOT NULL,
  location TEXT NOT NULL DEFAULT '',
  area_sqft REAL,
  tenements INTEGER,
  stage TEXT NOT NULL DEFAULT 'Identified',
  contact_name TEXT NOT NULL DEFAULT '',
  contact_phone TEXT NOT NULL DEFAULT '',
  owner_id INTEGER REFERENCES users(id),
  notes TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS redevelopment_log (
  id INTEGER PRIMARY KEY,
  deal_id INTEGER NOT NULL REFERENCES redevelopment(id),
  body TEXT NOT NULL,
  actor_id INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS device_tokens (
  token TEXT PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS meta_events (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL,
  event_name TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  attempts INTEGER NOT NULL DEFAULT 0,
  error TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  sent_at TEXT,
  UNIQUE (lead_id, event_name)
);
CREATE TABLE IF NOT EXISTS lead_routes (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  enabled INTEGER NOT NULL DEFAULT 1,
  priority INTEGER NOT NULL DEFAULT 100,
  match_source TEXT NOT NULL DEFAULT '',
  match_campaign TEXT NOT NULL DEFAULT '',
  match_adset TEXT NOT NULL DEFAULT '',
  match_ad TEXT NOT NULL DEFAULT '',
  match_form TEXT NOT NULL DEFAULT '',
  project_id INTEGER,
  user_ids TEXT NOT NULL DEFAULT '[]',
  mode TEXT NOT NULL DEFAULT 'round_robin',
  next_index INTEGER NOT NULL DEFAULT 0,
  last_used_at TEXT
);
CREATE TABLE IF NOT EXISTS meta_pages (
  id INTEGER PRIMARY KEY,
  page_id TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL,
  token TEXT NOT NULL,
  enabled INTEGER NOT NULL DEFAULT 1,
  last_sync_at TEXT,
  last_error TEXT NOT NULL DEFAULT '',
  leads_pulled INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS meta_seen (
  meta_lead_id TEXT PRIMARY KEY,
  lead_id INTEGER NOT NULL,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS workflow_rules (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  enabled INTEGER NOT NULL DEFAULT 1,
  trigger TEXT NOT NULL,
  conditions TEXT NOT NULL DEFAULT '{}',
  action TEXT NOT NULL,
  config TEXT NOT NULL DEFAULT '{}',
  runs INTEGER NOT NULL DEFAULT 0,
  last_run_at TEXT,
  created_by INTEGER NOT NULL REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS workflow_runs (
  rule_id INTEGER NOT NULL REFERENCES workflow_rules(id) ON DELETE CASCADE,
  lead_id INTEGER NOT NULL,
  occasion TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  PRIMARY KEY (rule_id, lead_id, occasion)
);
CREATE TABLE IF NOT EXISTS push_subscriptions (
  endpoint TEXT PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  keys TEXT NOT NULL,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
`);

/** Adds a column to an existing database, so upgrades keep all current data. */
function addColumn(table: string, column: string, definition: string) {
  const columns = db.prepare(`PRAGMA table_info(${table})`).all() as { name: string }[];
  if (!columns.some((c) => c.name === column)) db.exec(`ALTER TABLE ${table} ADD COLUMN ${column} ${definition}`);
}

addColumn('leads', 'bot_state', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'bot_tries', 'INTEGER NOT NULL DEFAULT 0');
addColumn('leads', 'partner_id', 'INTEGER REFERENCES partners(id)');
addColumn('users', 'totp_secret', `TEXT NOT NULL DEFAULT ''`);
addColumn('users', 'totp_enabled', 'INTEGER NOT NULL DEFAULT 0');
addColumn('users', 'totp_last_step', 'INTEGER NOT NULL DEFAULT 0');
addColumn('users', 'recovery_codes', `TEXT NOT NULL DEFAULT '[]'`);
addColumn('users', 'google_tokens', `TEXT NOT NULL DEFAULT ''`);
addColumn('users', 'google_email', `TEXT NOT NULL DEFAULT ''`);
// The pages a person pinned to the top of their menu, as JSON. NULL means they never chose, so the starting pins for their role apply.
addColumn('users', 'nav_pins', 'TEXT');
addColumn('projects', 'gst_percent', 'REAL');
addColumn('projects', 'stamp_duty_percent', 'REAL');
addColumn('projects', 'registration_lakhs', 'REAL');
addColumn('projects', 'other_charges_lakhs', 'REAL');
addColumn('site_visits', 'google_event_id', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'sentiment', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'intent', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'language', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'drip_count', 'INTEGER NOT NULL DEFAULT 0');
addColumn('leads', 'inactive_alerted', 'INTEGER NOT NULL DEFAULT 0');
addColumn('users', 'languages', `TEXT NOT NULL DEFAULT ''`);
addColumn('wa_templates', 'header_type', `TEXT NOT NULL DEFAULT 'NONE'`);
addColumn('wa_templates', 'header_url', `TEXT NOT NULL DEFAULT ''`);
addColumn('wa_templates', 'buttons', `TEXT NOT NULL DEFAULT '[]'`);
addColumn('wa_messages', 'media_url', `TEXT NOT NULL DEFAULT ''`);
addColumn('wa_messages', 'media_type', `TEXT NOT NULL DEFAULT ''`);
addColumn('projects', 'call_script', `TEXT NOT NULL DEFAULT ''`);
addColumn('projects', 'objections', `TEXT NOT NULL DEFAULT ''`);
addColumn('site_visits', 'latitude', 'REAL');
addColumn('site_visits', 'longitude', 'REAL');

addColumn('calls', 'pending', 'INTEGER NOT NULL DEFAULT 0');
addColumn('leads', 'call_list_id', 'INTEGER');
addColumn('tasks', 'reminded', 'INTEGER NOT NULL DEFAULT 0');
addColumn('users', 'manager_id', 'INTEGER');
addColumn('leads', 'adset', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'ad', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'form_name', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'last_disposition', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'profile', `TEXT NOT NULL DEFAULT '{}'`);
addColumn('leads', 'merged_into', 'INTEGER');
addColumn('bookings', 'portal_hash', `TEXT NOT NULL DEFAULT ''`);
addColumn('tasks', 'snoozes', 'INTEGER NOT NULL DEFAULT 0');
addColumn('tasks', 'overdue_alerts', 'INTEGER NOT NULL DEFAULT 0');
addColumn('tasks', 'last_overdue_at', 'TEXT');
addColumn('tasks', 'escalated', 'INTEGER NOT NULL DEFAULT 0');
addColumn('notifications', 'kind', `TEXT NOT NULL DEFAULT ''`);
addColumn('users', 'alert_prefs', `TEXT NOT NULL DEFAULT '{}'`);
addColumn('users', 'sound_prefs', `TEXT NOT NULL DEFAULT '{}'`);
addColumn('users', 'data_scope', `TEXT NOT NULL DEFAULT ''`);
addColumn('users', 'team', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'wa_number_id', 'INTEGER');
addColumn('wa_messages', 'number_id', 'INTEGER');
addColumn('wa_messages', 'source', `TEXT NOT NULL DEFAULT ''`);
addColumn('sessions', 'remember', 'INTEGER NOT NULL DEFAULT 0');
addColumn('wa_campaigns', 'number_id', 'INTEGER');
addColumn('ad_spend', 'campaign', `TEXT NOT NULL DEFAULT ''`);

db.exec(`
CREATE TABLE IF NOT EXISTS call_lists (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  project_id INTEGER REFERENCES projects(id),
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS user_permissions (
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  action TEXT NOT NULL,
  allowed INTEGER NOT NULL,
  PRIMARY KEY (user_id, action)
);
CREATE TABLE IF NOT EXISTS wa_numbers (
  id INTEGER PRIMARY KEY,
  label TEXT NOT NULL,
  display_number TEXT NOT NULL UNIQUE,
  phone_number_id TEXT NOT NULL UNIQUE,
  token TEXT NOT NULL DEFAULT '',
  user_id INTEGER UNIQUE REFERENCES users(id) ON DELETE SET NULL,
  daily_limit INTEGER NOT NULL DEFAULT 250,
  status TEXT NOT NULL DEFAULT 'active',
  quality TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS media_assets (
  id INTEGER PRIMARY KEY,
  project_id INTEGER REFERENCES projects(id),
  title TEXT NOT NULL,
  kind TEXT NOT NULL,
  filename TEXT NOT NULL,
  mime TEXT NOT NULL,
  size INTEGER NOT NULL,
  storage_name TEXT NOT NULL UNIQUE,
  token TEXT NOT NULL UNIQUE,
  uploaded_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS notification_sounds (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  mime TEXT NOT NULL,
  size INTEGER NOT NULL,
  duration_ms INTEGER,
  storage_name TEXT NOT NULL UNIQUE,
  uploaded_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS saved_filters (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  query TEXT NOT NULL,
  UNIQUE (user_id, name)
);
CREATE TABLE IF NOT EXISTS targets (
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  month TEXT NOT NULL,
  calls INTEGER NOT NULL DEFAULT 0,
  visits INTEGER NOT NULL DEFAULT 0,
  bookings INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (user_id, month)
);
CREATE TABLE IF NOT EXISTS report_runs (
  id INTEGER PRIMARY KEY,
  period TEXT NOT NULL,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  channel TEXT NOT NULL,
  status TEXT NOT NULL,
  summary TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
`);
addColumn('wa_numbers', 'phone_app', 'INTEGER NOT NULL DEFAULT 0');
addColumn('wa_numbers', 'history_status', `TEXT NOT NULL DEFAULT ''`);
addColumn('partners', 'manager_id', 'INTEGER REFERENCES users(id)');
addColumn('partners', 'area', `TEXT NOT NULL DEFAULT ''`);
addColumn('partners', 'next_contact_on', 'TEXT');
addColumn('partners', 'last_contact_at', 'TEXT');
addColumn('targets', 'goals', `TEXT NOT NULL DEFAULT '{}'`);

db.exec(`
CREATE TABLE IF NOT EXISTS partner_contacts (
  id INTEGER PRIMARY KEY,
  partner_id INTEGER NOT NULL REFERENCES partners(id),
  user_id INTEGER REFERENCES users(id),
  kind TEXT NOT NULL,
  notes TEXT NOT NULL DEFAULT '',
  next_contact_on TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_partner_contacts ON partner_contacts(partner_id);
CREATE TABLE IF NOT EXISTS payment_followups (
  id INTEGER PRIMARY KEY,
  payment_id INTEGER NOT NULL REFERENCES payments(id),
  user_id INTEGER REFERENCES users(id),
  outcome TEXT NOT NULL,
  notes TEXT NOT NULL DEFAULT '',
  promised_on TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_payment_followups ON payment_followups(payment_id);
CREATE TABLE IF NOT EXISTS absences (
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date TEXT NOT NULL,
  reason TEXT NOT NULL DEFAULT '',
  marked_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  PRIMARY KEY (user_id, date)
);
CREATE TABLE IF NOT EXISTS bulletins (
  id INTEGER PRIMARY KEY,
  text TEXT NOT NULL,
  kind TEXT NOT NULL DEFAULT 'news',
  starts_on TEXT NOT NULL,
  ends_on TEXT NOT NULL,
  roles TEXT NOT NULL DEFAULT '[]',
  active INTEGER NOT NULL DEFAULT 1,
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
`);
db.exec(`
CREATE TABLE IF NOT EXISTS mkt_briefs (
  id INTEGER PRIMARY KEY,
  project_id INTEGER NOT NULL REFERENCES projects(id),
  title TEXT NOT NULL,
  goal TEXT NOT NULL DEFAULT '',
  budget_inr REAL NOT NULL,
  days INTEGER NOT NULL DEFAULT 14,
  notes TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'draft',
  stage TEXT NOT NULL DEFAULT '',
  error TEXT NOT NULL DEFAULT '',
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS mkt_runs (
  id INTEGER PRIMARY KEY,
  brief_id INTEGER REFERENCES mkt_briefs(id) ON DELETE CASCADE,
  agent TEXT NOT NULL,
  status TEXT NOT NULL,
  output TEXT NOT NULL DEFAULT '{}',
  provider TEXT NOT NULL DEFAULT '',
  model TEXT NOT NULL DEFAULT '',
  simulated INTEGER NOT NULL DEFAULT 0,
  error TEXT NOT NULL DEFAULT '',
  ms INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_mkt_runs_brief ON mkt_runs(brief_id);
CREATE TABLE IF NOT EXISTS mkt_plans (
  id INTEGER PRIMARY KEY,
  brief_id INTEGER NOT NULL REFERENCES mkt_briefs(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  payload TEXT NOT NULL,
  issues TEXT NOT NULL DEFAULT '[]',
  status TEXT NOT NULL DEFAULT 'draft',
  meta_campaign_id TEXT NOT NULL DEFAULT '',
  meta_ids TEXT NOT NULL DEFAULT '{}',
  simulated INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS mkt_actions (
  id INTEGER PRIMARY KEY,
  kind TEXT NOT NULL,
  plan_id INTEGER REFERENCES mkt_plans(id) ON DELETE CASCADE,
  campaign TEXT NOT NULL DEFAULT '',
  payload TEXT NOT NULL DEFAULT '{}',
  reason TEXT NOT NULL DEFAULT '',
  source TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'pending',
  result TEXT NOT NULL DEFAULT '',
  reviewed_by INTEGER REFERENCES users(id),
  reviewed_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS mkt_insights (
  day TEXT NOT NULL,
  campaign_id TEXT NOT NULL,
  campaign TEXT NOT NULL,
  spend REAL NOT NULL DEFAULT 0,
  impressions INTEGER NOT NULL DEFAULT 0,
  reach INTEGER NOT NULL DEFAULT 0,
  clicks INTEGER NOT NULL DEFAULT 0,
  leads INTEGER NOT NULL DEFAULT 0,
  simulated INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (day, campaign_id)
);
CREATE TABLE IF NOT EXISTS mkt_reports (
  id INTEGER PRIMARY KEY,
  period TEXT NOT NULL,
  from_day TEXT NOT NULL,
  to_day TEXT NOT NULL,
  data TEXT NOT NULL,
  simulated INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
`);
db.exec(`
CREATE TABLE IF NOT EXISTS call_devices (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device_key TEXT NOT NULL,
  name TEXT NOT NULL DEFAULT '',
  manufacturer TEXT NOT NULL DEFAULT '',
  model TEXT NOT NULL DEFAULT '',
  android_version TEXT NOT NULL DEFAULT '',
  app_version TEXT NOT NULL DEFAULT '',
  token_hash TEXT NOT NULL UNIQUE,
  token_expires_at TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'active',
  registered_at TEXT NOT NULL DEFAULT (datetime('now')),
  last_seen_at TEXT,
  last_upload_at TEXT,
  UNIQUE (user_id, device_key)
);
CREATE TABLE IF NOT EXISTS call_recordings (
  id INTEGER PRIMARY KEY,
  call_id INTEGER REFERENCES calls(id),
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  user_id INTEGER REFERENCES users(id),
  source TEXT NOT NULL,
  device_id INTEGER REFERENCES call_devices(id),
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
CREATE INDEX IF NOT EXISTS idx_call_recordings_lead ON call_recordings(lead_id);
CREATE INDEX IF NOT EXISTS idx_call_recordings_user ON call_recordings(user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_call_recordings_call ON call_recordings(call_id);
CREATE INDEX IF NOT EXISTS idx_calls_user_time ON calls(user_id, created_at);
`);
addColumn('calls', 'synced_duration', 'INTEGER NOT NULL DEFAULT 0');
addColumn('site_visits', 'confirmed_at', 'TEXT');
addColumn('site_visits', 'reschedules', 'INTEGER NOT NULL DEFAULT 0');
addColumn('site_visits', 'next_step', `TEXT NOT NULL DEFAULT ''`);
addColumn('site_visits', 'closed_at', 'TEXT');
addColumn('users', 'weekly_off', `TEXT NOT NULL DEFAULT ''`);
addColumn('users', 'shift_start', `TEXT NOT NULL DEFAULT ''`);
addColumn('users', 'shift_end', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'kyc_pan_enc', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'kyc_aadhaar_last4', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'kyc_aadhaar_hash', `TEXT NOT NULL DEFAULT ''`);

// ---------- Call module version 2 (docs/CALL-MODULE-PLAN.md, section 3). Additive only. ----------
addColumn('call_devices', 'android_id', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'phone_uid', `TEXT NOT NULL DEFAULT ''`); // identity of the physical phone, set once
addColumn('call_devices', 'assigned_at', 'TEXT'); // when this employee got this phone
addColumn('call_devices', 'released_at', 'TEXT'); // when they stopped having it
addColumn('call_devices', 'sdk_int', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'app_version_code', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'dialer_package', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'dialer_label', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'battery_percent', 'INTEGER');
addColumn('call_devices', 'charging', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'network', `TEXT NOT NULL DEFAULT ''`); // wifi | mobile | none | ''
addColumn('call_devices', 'permissions', `TEXT NOT NULL DEFAULT '{}'`); // JSON, see heartbeat
addColumn('call_devices', 'recording_source', `TEXT NOT NULL DEFAULT ''`); // mediastore | folder | none | ''
addColumn('call_devices', 'recording_folder', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'queue_calls', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'queue_pending', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'queue_failed', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'last_failures', `TEXT NOT NULL DEFAULT '[]'`); // JSON, newest 20
addColumn('call_devices', 'last_error', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_devices', 'free_storage_mb', 'INTEGER');
addColumn('call_devices', 'last_call_sync_at', 'TEXT');
addColumn('call_devices', 'last_call_s', 'INTEGER NOT NULL DEFAULT 0'); // newest call start stored for this phone, epoch seconds
addColumn('call_devices', 'compat_status', `TEXT NOT NULL DEFAULT 'unknown'`); // unknown | compatible | partial | not_compatible
addColumn('call_devices', 'compat_checked_at', 'TEXT');
addColumn('call_devices', 'notice_ack_at', 'TEXT');
addColumn('call_devices', 'policy_version_seen', 'INTEGER NOT NULL DEFAULT 0');

addColumn('call_recordings', 'phone_call_id', 'INTEGER');
addColumn('call_recordings', 'flagged_at', 'TEXT');
addColumn('call_recordings', 'flagged_by', 'INTEGER');
addColumn('call_recordings', 'flag_reason', `TEXT NOT NULL DEFAULT ''`);

// Safe to repeat: only fills rows made before these columns existed.
db.exec(`
UPDATE call_devices SET phone_uid = device_key WHERE phone_uid = '';
UPDATE call_devices SET assigned_at = registered_at WHERE assigned_at IS NULL;
`);

db.exec(`
CREATE TABLE IF NOT EXISTS phone_calls (
  id INTEGER PRIMARY KEY,
  device_id INTEGER NOT NULL REFERENCES call_devices(id),
  phone_uid TEXT NOT NULL,
  user_id INTEGER NOT NULL REFERENCES users(id),
  origin TEXT NOT NULL DEFAULT 'log',
  type TEXT NOT NULL,
  answered INTEGER NOT NULL DEFAULT 0,
  number TEXT NOT NULL DEFAULT '',
  number_raw TEXT NOT NULL DEFAULT '',
  started_at TEXT NOT NULL,
  started_s INTEGER NOT NULL,
  duration_seconds INTEGER NOT NULL DEFAULT 0,
  sim_id TEXT NOT NULL DEFAULT '',
  log_id TEXT NOT NULL DEFAULT '',
  lead_id INTEGER REFERENCES leads(id),
  call_id INTEGER REFERENCES calls(id),
  match_status TEXT NOT NULL DEFAULT 'unmatched',
  match_method TEXT NOT NULL DEFAULT '',
  match_candidates TEXT NOT NULL DEFAULT '[]',
  contact_kind TEXT NOT NULL DEFAULT '',
  contact_label TEXT NOT NULL DEFAULT '',
  matched_by INTEGER REFERENCES users(id),
  matched_at TEXT,
  recording_status TEXT NOT NULL DEFAULT 'none',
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
  phone TEXT NOT NULL,
  label TEXT NOT NULL DEFAULT '',
  source TEXT NOT NULL DEFAULT 'manual',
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
  purpose TEXT NOT NULL DEFAULT 'review',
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
  phone TEXT PRIMARY KEY,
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
  status TEXT NOT NULL,
  claimed_status TEXT NOT NULL DEFAULT '',
  recording_source TEXT NOT NULL DEFAULT '',
  recording_folder TEXT NOT NULL DEFAULT '',
  recording_format TEXT NOT NULL DEFAULT '',
  detection_delay_seconds INTEGER,
  upload_result TEXT NOT NULL DEFAULT '',
  test_parked_id INTEGER,
  checks TEXT NOT NULL DEFAULT '[]',
  scenarios TEXT NOT NULL DEFAULT '{}',
  notes TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_device_reports ON call_device_reports(device_id, id);

CREATE TABLE IF NOT EXISTS call_ai (
  id INTEGER PRIMARY KEY,
  recording_id INTEGER NOT NULL UNIQUE REFERENCES call_recordings(id) ON DELETE CASCADE,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  phone_call_id INTEGER,
  status TEXT NOT NULL DEFAULT 'queued',
  step TEXT NOT NULL DEFAULT 'full',
  error TEXT NOT NULL DEFAULT '',
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at TEXT,
  requested_by INTEGER REFERENCES users(id),
  audio_seconds INTEGER NOT NULL DEFAULT 0,
  transcript TEXT NOT NULL DEFAULT '',
  transcript_language TEXT NOT NULL DEFAULT '',
  analysis TEXT NOT NULL DEFAULT '',
  summary TEXT NOT NULL DEFAULT '',
  qualification TEXT NOT NULL DEFAULT '',
  interest_level TEXT NOT NULL DEFAULT '',
  objections TEXT NOT NULL DEFAULT '[]',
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
  kind TEXT NOT NULL,
  payload TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'suggested',
  result_id INTEGER,
  decided_by INTEGER REFERENCES users(id),
  decided_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_call_ai_sugg ON call_ai_suggestions(call_ai_id);
CREATE INDEX IF NOT EXISTS idx_call_ai_sugg_lead ON call_ai_suggestions(lead_id, status);
`);
// Audio already handed to AI today by earlier runs of the same job, so running one call again cannot slip past the daily limit.
addColumn('call_ai', 'spent_seconds', 'INTEGER NOT NULL DEFAULT 0');
// "Who listened" and the listen check both look the log up by what was touched.
db.exec('CREATE INDEX IF NOT EXISTS idx_audit_entity ON audit_log(entity, entity_id)');
// Two things only a person can judge after a working day with the phone, written on its compatibility report.
addColumn('call_device_reports', 'battery_impact', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_device_reports', 'background_reliability', `TEXT NOT NULL DEFAULT ''`);

// ---------- Admin delete with a 30-day trash (docs/CALL-DELETE-BRIEF.md). Additive only. ----------
// A delete only sets deleted_at. The scheduler removes the row and its file 30 days later.
// delete_group names the listed item a hidden child went with ("c12" = call 12), so restoring that item brings its children back.
for (const table of ['call_recordings', 'call_recordings_parked', 'phone_calls', 'call_ai', 'call_devices']) {
  addColumn(table, 'deleted_at', 'TEXT');
  addColumn(table, 'deleted_by', 'INTEGER');
  addColumn(table, 'delete_group', `TEXT NOT NULL DEFAULT ''`);
}
addColumn('phone_calls', 'recording_deleted_by', 'INTEGER');
// A call's timeline line on the lead is hidden, not removed, while the call is in the trash.
addColumn('activities', 'hidden_at', 'TEXT');
db.exec(`
CREATE INDEX IF NOT EXISTS idx_call_recordings_deleted ON call_recordings(deleted_at);
CREATE INDEX IF NOT EXISTS idx_parked_deleted ON call_recordings_parked(deleted_at);
CREATE INDEX IF NOT EXISTS idx_phone_calls_deleted ON phone_calls(deleted_at);
`);

// ---------- Call module version 3 (CallBix parity, Real Estate AI Intelligence, Dual-SIM & Policy Engine). Additive only. ----------
addColumn('call_ai', 'edited_by', 'INTEGER REFERENCES users(id)');
addColumn('call_ai', 'edited_at', 'TEXT');
addColumn('call_ai', 'original_summary', `TEXT NOT NULL DEFAULT ''`);
addColumn('call_ai', 'real_estate', `TEXT NOT NULL DEFAULT '{}'`);
addColumn('call_ai', 'conversion_probability', 'INTEGER');
addColumn('call_ai', 'agent_score', 'INTEGER');
addColumn('call_ai', 'customer_sentiment', `TEXT NOT NULL DEFAULT ''`);

addColumn('call_devices', 'selected_sim', `TEXT NOT NULL DEFAULT 'all'`);
addColumn('call_devices', 'sim_slots', `TEXT NOT NULL DEFAULT '[]'`);
addColumn('call_devices', 'private_numbers_count', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_devices', 'call_state', `TEXT NOT NULL DEFAULT 'idle'`);
addColumn('call_devices', 'call_state_at', 'TEXT');

addColumn('phone_calls', 'callback_task_id', 'INTEGER');

// ---------- Fresh-lead SLA steps (warning before the deadline, escalation after it). Additive only. ----------
addColumn('leads', 'sla_warned', 'INTEGER NOT NULL DEFAULT 0');
addColumn('leads', 'sla_escalated', 'INTEGER NOT NULL DEFAULT 0');

// ---------- Inventory for real buildings: saleable area, facing and a note per flat. Additive only. ----------
addColumn('units', 'saleable_sqft', 'REAL');
addColumn('units', 'facing', `TEXT NOT NULL DEFAULT ''`);
addColumn('units', 'note', `TEXT NOT NULL DEFAULT ''`);
// Basic rate in ₹ per sq ft (on saleable area, or carpet when there is no saleable). When set, price = rate × area.
addColumn('units', 'rate_psf', 'REAL');

// ---------- A calling-list number that later enquired through a real channel (Meta, website, WhatsApp...). Additive. ----------
addColumn('leads', 'enquired_at', 'TEXT');

// ---------- One-time codes that sign the CRM app's built-in call sync in. Additive only. ----------
db.exec(`
CREATE INDEX IF NOT EXISTS idx_phone_calls_user_s ON phone_calls(user_id, started_s);
CREATE TABLE IF NOT EXISTS call_pair_codes (
  code_hash TEXT PRIMARY KEY,
  user_id INTEGER NOT NULL,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
`);

// ---------- Lead score with reasons, temperatures set by a person, AI suggestions, hot board. Additive only. ----------
addColumn('leads', 'score_factors', 'TEXT');
addColumn('leads', 'temperature_set_by', 'INTEGER');
addColumn('leads', 'temperature_set_at', 'TEXT');
addColumn('leads', 'temperature_note', `TEXT NOT NULL DEFAULT ''`);
addColumn('leads', 'hot_at', 'TEXT');
db.exec(`
CREATE TABLE IF NOT EXISTS score_events (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL,
  points INTEGER NOT NULL DEFAULT 0,
  reason TEXT NOT NULL,
  source TEXT NOT NULL,
  score_after INTEGER,
  temperature_after TEXT,
  actor_id INTEGER,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_score_events_lead ON score_events(lead_id, id);
CREATE TABLE IF NOT EXISTS lead_suggestions (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL,
  kind TEXT NOT NULL,
  value TEXT NOT NULL,
  reason TEXT NOT NULL DEFAULT '',
  source TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  decided_by INTEGER,
  decided_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_lead_suggestions ON lead_suggestions(lead_id, status);
CREATE INDEX IF NOT EXISTS idx_leads_temperature ON leads(temperature, stage);
CREATE INDEX IF NOT EXISTS idx_tasks_lead ON tasks(lead_id, completed_at, due_at);
CREATE INDEX IF NOT EXISTS idx_site_visits_lead ON site_visits(lead_id, status);
CREATE INDEX IF NOT EXISTS idx_calls_time ON calls(created_at);
CREATE INDEX IF NOT EXISTS idx_bookings_lead ON bookings(lead_id, status);
`);

// ---------- Campaign lists (CP and database calling): every uploaded row, rolling top-ups, list members. Additive only. ----------
addColumn('call_lists', 'kind', `TEXT NOT NULL DEFAULT 'Database'`);
addColumn('call_lists', 'rolling', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_lists', 'batch_size', 'INTEGER NOT NULL DEFAULT 50');
addColumn('call_lists', 'refill_below', 'INTEGER NOT NULL DEFAULT 10');
addColumn('call_lists', 'refill_size', 'INTEGER NOT NULL DEFAULT 25');
addColumn('call_lists', 'idle_hours', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_lists', 'paused', 'INTEGER NOT NULL DEFAULT 0');
addColumn('call_lists', 'consent_source', `TEXT NOT NULL DEFAULT ''`);
db.exec(`
CREATE TABLE IF NOT EXISTS call_list_rows (
  id INTEGER PRIMARY KEY,
  list_id INTEGER NOT NULL REFERENCES call_lists(id) ON DELETE CASCADE,
  row_no INTEGER NOT NULL,
  name TEXT NOT NULL DEFAULT '',
  phone TEXT NOT NULL DEFAULT '',
  raw TEXT NOT NULL DEFAULT '{}',
  status TEXT NOT NULL,
  reason TEXT NOT NULL DEFAULT '',
  lead_id INTEGER,
  assigned_to INTEGER,
  assigned_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_call_list_rows ON call_list_rows(list_id, status, id);
CREATE INDEX IF NOT EXISTS idx_leads_call_list ON leads(call_list_id, owner_id);
CREATE INDEX IF NOT EXISTS idx_call_list_rows_person ON call_list_rows(assigned_to, assigned_at);
CREATE INDEX IF NOT EXISTS idx_calls_lead ON calls(lead_id);
CREATE INDEX IF NOT EXISTS idx_audit_actor ON audit_log(actor_id, created_at);
CREATE INDEX IF NOT EXISTS idx_activities_actor ON activities(actor_id, created_at);
CREATE TABLE IF NOT EXISTS call_list_members (
  list_id INTEGER NOT NULL REFERENCES call_lists(id) ON DELETE CASCADE,
  user_id INTEGER NOT NULL,
  active INTEGER NOT NULL DEFAULT 1,
  PRIMARY KEY (list_id, user_id)
);
`);

// ---------- Unusual-activity flags (Security alerts). Additive only. ----------
db.exec(`
CREATE TABLE IF NOT EXISTS activity_flags (
  id INTEGER PRIMARY KEY,
  rule TEXT NOT NULL,
  severity TEXT NOT NULL DEFAULT 'medium',
  user_id INTEGER REFERENCES users(id),
  title TEXT NOT NULL,
  detail TEXT NOT NULL DEFAULT '',
  link TEXT NOT NULL DEFAULT '',
  count INTEGER NOT NULL DEFAULT 1,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  last_at TEXT NOT NULL DEFAULT (datetime('now')),
  reviewed_at TEXT,
  reviewed_by INTEGER REFERENCES users(id),
  review_note TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS idx_activity_flags_open ON activity_flags(reviewed_at, last_at);
CREATE INDEX IF NOT EXISTS idx_audit_actor_action ON audit_log(actor_id, action, created_at);
`);

// ---------- AI executive (Release A): server-side conversations, tool calls and usage. Additive only. ----------
db.exec(`
CREATE TABLE IF NOT EXISTS ai_conversations (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id),
  title TEXT NOT NULL DEFAULT '',
  lead_id INTEGER,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_conversations_user ON ai_conversations(user_id, updated_at);
CREATE TABLE IF NOT EXISTS ai_messages (
  id INTEGER PRIMARY KEY,
  conversation_id INTEGER NOT NULL REFERENCES ai_conversations(id) ON DELETE CASCADE,
  role TEXT NOT NULL,
  content TEXT NOT NULL,
  provider TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_messages_conversation ON ai_messages(conversation_id, id);
CREATE TABLE IF NOT EXISTS ai_tool_calls (
  id INTEGER PRIMARY KEY,
  conversation_id INTEGER REFERENCES ai_conversations(id) ON DELETE SET NULL,
  user_id INTEGER NOT NULL REFERENCES users(id),
  tool TEXT NOT NULL,
  args TEXT NOT NULL DEFAULT '{}',
  status TEXT NOT NULL,
  error TEXT NOT NULL DEFAULT '',
  result_rows INTEGER,
  duration_ms INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_tool_calls_user ON ai_tool_calls(user_id, created_at);
CREATE TABLE IF NOT EXISTS ai_usage (
  id INTEGER PRIMARY KEY,
  user_id INTEGER REFERENCES users(id),
  conversation_id INTEGER,
  purpose TEXT NOT NULL DEFAULT 'converse',
  provider TEXT NOT NULL,
  model TEXT NOT NULL,
  input_tokens INTEGER NOT NULL DEFAULT 0,
  output_tokens INTEGER NOT NULL DEFAULT 0,
  cache_read_tokens INTEGER NOT NULL DEFAULT 0,
  cache_write_tokens INTEGER NOT NULL DEFAULT 0,
  cost_usd REAL NOT NULL DEFAULT 0,
  ok INTEGER NOT NULL DEFAULT 1,
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_usage_day ON ai_usage(created_at);
CREATE INDEX IF NOT EXISTS idx_ai_usage_user ON ai_usage(user_id, created_at);
`);

// ---------- AI executive (Release C): changes waiting for the employee's Yes. Additive only. ----------
db.exec(`
CREATE TABLE IF NOT EXISTS ai_pending_actions (
  id INTEGER PRIMARY KEY,
  conversation_id INTEGER REFERENCES ai_conversations(id) ON DELETE SET NULL,
  user_id INTEGER NOT NULL REFERENCES users(id),
  tool TEXT NOT NULL,
  args TEXT NOT NULL DEFAULT '{}',
  summary TEXT NOT NULL DEFAULT '',
  records TEXT NOT NULL DEFAULT '[]',
  record_count INTEGER NOT NULL DEFAULT 0,
  fingerprint TEXT NOT NULL DEFAULT '',
  risk TEXT NOT NULL DEFAULT 'normal',
  needs_reason INTEGER NOT NULL DEFAULT 0,
  question TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'pending',
  confirm_key TEXT NOT NULL UNIQUE,
  dedupe_key TEXT NOT NULL DEFAULT '',
  expires_at TEXT NOT NULL,
  decided_by INTEGER REFERENCES users(id),
  decided_at TEXT,
  decided_via TEXT NOT NULL DEFAULT '',
  approved_by INTEGER REFERENCES users(id),
  approved_at TEXT,
  reason TEXT NOT NULL DEFAULT '',
  result TEXT NOT NULL DEFAULT '{}',
  outcome TEXT NOT NULL DEFAULT '',
  error TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_pending_actions_user ON ai_pending_actions(user_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_ai_pending_actions_conversation ON ai_pending_actions(conversation_id, id);
CREATE INDEX IF NOT EXISTS idx_ai_pending_actions_open ON ai_pending_actions(status, expires_at);
`);

// ---------- AI executive (Release D): custom commands and multi-step jobs. Additive only. ----------
db.exec(`
CREATE TABLE IF NOT EXISTS ai_commands (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  draft TEXT NOT NULL DEFAULT '{}',
  published TEXT,
  version INTEGER NOT NULL DEFAULT 1,
  published_version INTEGER,
  tested_version INTEGER,
  status TEXT NOT NULL DEFAULT 'draft',
  created_by INTEGER REFERENCES users(id),
  updated_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE TABLE IF NOT EXISTS ai_jobs (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id),
  command_id INTEGER REFERENCES ai_commands(id) ON DELETE SET NULL,
  command_version INTEGER,
  conversation_id INTEGER REFERENCES ai_conversations(id) ON DELETE SET NULL,
  title TEXT NOT NULL DEFAULT '',
  def TEXT NOT NULL DEFAULT '{}',
  message TEXT NOT NULL DEFAULT '',
  dry_run INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'queued',
  step_index INTEGER NOT NULL DEFAULT 0,
  step_total INTEGER NOT NULL DEFAULT 0,
  progress TEXT NOT NULL DEFAULT '',
  state TEXT NOT NULL DEFAULT '{}',
  cancel_requested INTEGER NOT NULL DEFAULT 0,
  pending_action_id INTEGER REFERENCES ai_pending_actions(id) ON DELETE SET NULL,
  final_text TEXT NOT NULL DEFAULT '',
  error TEXT NOT NULL DEFAULT '',
  cost_usd REAL NOT NULL DEFAULT 0,
  heartbeat_at TEXT,
  started_at TEXT,
  finished_at TEXT,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_jobs_user ON ai_jobs(user_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_ai_jobs_status ON ai_jobs(status, heartbeat_at);
CREATE TABLE IF NOT EXISTS ai_job_steps (
  id INTEGER PRIMARY KEY,
  job_id INTEGER NOT NULL REFERENCES ai_jobs(id) ON DELETE CASCADE,
  idx INTEGER NOT NULL,
  kind TEXT NOT NULL,
  label TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'running',
  summary TEXT NOT NULL DEFAULT '',
  result TEXT NOT NULL DEFAULT '',
  preview TEXT,
  error TEXT NOT NULL DEFAULT '',
  started_at TEXT,
  finished_at TEXT,
  UNIQUE(job_id, idx)
);
`);
addColumn('ai_pending_actions', 'job_id', 'INTEGER');
addColumn('ai_pending_actions', 'force_approval', 'INTEGER NOT NULL DEFAULT 0');

// ---------- Claude connector (remote MCP, read-only): one row per connection a person allowed. Only token hashes are kept. ----------
db.exec(`
CREATE TABLE IF NOT EXISTS mcp_grants (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  client_name TEXT NOT NULL DEFAULT '',
  client_id TEXT NOT NULL,
  access_hash TEXT,
  access_expires_at TEXT,
  refresh_hash TEXT,
  refresh_expires_at TEXT,
  scope TEXT NOT NULL DEFAULT 'crm.read',
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  last_used_at TEXT,
  revoked_at TEXT,
  revoked_by INTEGER,
  prev_refresh_hash TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_mcp_grants_access ON mcp_grants(access_hash);
CREATE UNIQUE INDEX IF NOT EXISTS idx_mcp_grants_refresh ON mcp_grants(refresh_hash);
`);
// The refresh token a grant last replaced: using it again revokes the grant, even after a restart.
addColumn('mcp_grants', 'prev_refresh_hash', 'TEXT');
db.exec('CREATE UNIQUE INDEX IF NOT EXISTS idx_mcp_grants_prev_refresh ON mcp_grants(prev_refresh_hash);');

// ---------- Shared leads: one row per lead and person, each with their own work (docs/SHARED-LEADS-SPEC.md). Additive only. ----------
// Written only by services/sharedLeads.ts. A lead with no row here is a normal lead with one owner.
db.exec(`
CREATE TABLE IF NOT EXISTS lead_members (
  id INTEGER PRIMARY KEY,
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  user_id INTEGER NOT NULL REFERENCES users(id),
  project_id INTEGER REFERENCES projects(id),
  status TEXT NOT NULL DEFAULT 'active',          -- active | closed | removed
  closed_reason TEXT NOT NULL DEFAULT '',         -- do_not_contact | wrong_number | booked | stopped | handed_over | admin | deleted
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
  -- activity | activity_seen | activity_kept | visit | visit_from | approval | booking | document | score_event | suggestion | message | chat | chat_end |
  -- lead_phone | unit | handed_to | part_from | presales | consent
  kind TEXT NOT NULL,
  ref_id INTEGER NOT NULL,
  user_id INTEGER NOT NULL REFERENCES users(id),
  lead_id INTEGER NOT NULL,
  PRIMARY KEY (kind, ref_id, user_id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS idx_lead_work_owner_lead ON lead_work_owner(lead_id);

-- A caller typed in that the customer of a shared lead said yes to WhatsApp: what the lead said before. The other people on it keep
-- reading this until the customer or the office says something new. Who typed it is in lead_work_owner, kind 'consent'.
CREATE TABLE IF NOT EXISTS lead_consent_before (
  lead_id INTEGER PRIMARY KEY REFERENCES leads(id),
  wa_opt_in INTEGER NOT NULL,
  wa_opt_in_source TEXT NOT NULL,
  wa_opt_in_at TEXT,
  wa_opted_out_at TEXT
);

-- The channel partner that someone other than an admin set on their side of a shared lead. The other people on it do not read it until
-- an admin sets the partner. See services/partnerClaims.ts.
CREATE TABLE IF NOT EXISTS lead_partner_claims (
  lead_id INTEGER NOT NULL REFERENCES leads(id),
  user_id INTEGER NOT NULL REFERENCES users(id),
  partner_id INTEGER NOT NULL REFERENCES partners(id),
  PRIMARY KEY (lead_id, user_id)
);

-- The project of each person on a "send to several people" routing rule, and who is the main person.
CREATE TABLE IF NOT EXISTS lead_route_people (
  route_id INTEGER NOT NULL REFERENCES lead_routes(id) ON DELETE CASCADE,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  project_id INTEGER REFERENCES projects(id),
  is_main INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (route_id, user_id)
) WITHOUT ROWID;
`);

type Row = Record<string, any>;
type Params = SQLInputValue[];

export const all = <T = Row>(sql: string, ...p: Params) => db.prepare(sql).all(...p) as T[];
export const get = <T = Row>(sql: string, ...p: Params) => db.prepare(sql).get(...p) as T | undefined;
export const run = (sql: string, ...p: Params) => {
  const r = db.prepare(sql).run(...p);
  return { id: Number(r.lastInsertRowid), changes: Number(r.changes) };
};

let depth = 0;
let afterCommitQueue: (() => void)[] = [];
/**
 * Runs fn once the outermost transaction has committed (at once when there is none). Dropped on rollback, so an alert
 * or push about a change is never sent when the change itself was undone.
 */
export function afterCommit(fn: () => void) {
  if (depth > 0) { afterCommitQueue.push(fn); return; }
  fn();
}
/** Runs fn in a transaction. Nested calls join the outer transaction. */
export function tx<T>(fn: () => T): T {
  if (depth > 0) return fn();
  db.exec('BEGIN IMMEDIATE');
  depth++;
  let committed = false;
  try {
    const out = fn();
    db.exec('COMMIT');
    committed = true;
    return out;
  } catch (e) {
    db.exec('ROLLBACK');
    throw e;
  } finally {
    depth--;
    const queued = afterCommitQueue;
    afterCommitQueue = [];
    if (committed) {
      for (const f of queued) {
        try { f(); } catch (e) { console.error('[db] after-commit step failed', e); }
      }
    }
  }
}

export const nowIso = () => new Date().toISOString().slice(0, 19).replace('T', ' ');
/** Stored UTC timestamp (`YYYY-MM-DD HH:MM:SS`), offset by minutes from now. */
export const minutesFromNow = (m: number) => new Date(Date.now() + m * 60000).toISOString().slice(0, 19).replace('T', ' ');

export const getSetting = <T>(key: string, fallback: T): T => {
  const row = get<{ value: string }>('SELECT value FROM settings WHERE key = ?', key);
  return row ? (JSON.parse(row.value) as T) : fallback;
};
export const setSetting = (key: string, value: unknown) =>
  run('INSERT INTO settings(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value', key, JSON.stringify(value));
