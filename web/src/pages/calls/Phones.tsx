// The Phones tab: every company phone that has signed in to the Call Sync app, its health as the phone
// last reported it, and the actions an admin can take (switch off, allow again, unlink, hand to someone else).
import { BatteryCharging, BatteryMedium, CircleAlert, CircleCheck, Download, Smartphone, Trash2, Upload } from 'lucide-react';
import { useState, type FormEvent, type ReactNode } from 'react';
import { CountTabs } from '../../components/Filters.tsx';
import { Badge, Button, Card, CardHeader, Empty, ErrorNote, Input, Menu, Modal, Progress, Select, SelectField, StatusDot, TextField, TextareaField, cx, useAction, useToast } from '../../components/ui.tsx';
import { api, uploadWithProgress, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { ago, dateTime } from '../../lib/format.ts';
import { DeletePhoneModal, useCallDelete } from './Delete.tsx';
import { ListLoading, LoadError, SetupSteps, fileSize, useReloadOnChange, type CallParams } from './shared.tsx';

interface Device {
  id: number; name: string; manufacturer: string; model: string; android_version: string; app_version: string; status: string;
  registered_at: string; last_seen_at: string | null; last_upload_at: string | null; user_name: string; uploads: number;
  user_id: number; online: boolean; sdk_int: number; app_version_code: number; dialer_package: string; dialer_label: string;
  battery_percent: number | null; charging: boolean; network: string; permissions: Record<string, boolean>;
  recording_source: string; recording_folder: string; queue_calls: number; queue_pending: number; queue_failed: number;
  last_failures: { filename: string; error: string; attempts: number }[]; last_error: string; free_storage_mb: number | null; last_call_sync_at: string | null;
  compat_status: string; compat_checked_at: string | null; notice_ack_at: string | null; calls_today: number; uploads_today: number; policy_current: boolean;
  assigned_at: string | null; released_at: string | null;
  recording_folders?: { paths: string[]; method: 'auto' | 'manual'; last_new_file_at: string | null; reported_at: string; stale: boolean } | null;
  health_status?: string; troubleshooting?: string[]; selected_sim?: string; sim_slots?: string[]; private_numbers_count?: number; call_state?: string;
}
interface Scenario { result: string; note: string; evidence: string }
interface Report {
  id: number; device_id: number; user_name: string; created_at: string; manufacturer: string; model: string; android_version: string; app_version: string;
  dialer_package: string; dialer_label: string; status: string; claimed_status: string; recording_source: string; recording_folder: string; recording_format: string;
  detection_delay_seconds: number | null; upload_result: string; checks: { key: string; ok: boolean; detail: string }[]; scenarios: Record<string, Scenario>; notes: string;
  battery_impact: string; background_reliability: string;
}
interface AppFile { version_name: string; version_code: number; size: number; sha256: string; uploaded_at: string; uploaded_by: string }

const COMPAT: Record<string, [string, 'neutral' | 'green' | 'amber' | 'red']> = {
  unknown: ['Not tested yet', 'neutral'], compatible: ['Compatible', 'green'], partial: ['Calls only, no recordings', 'amber'], not_compatible: ['Not compatible', 'red'],
};
const CompatBadge = ({ status }: { status: string }) => { const [text, tone] = COMPAT[status] ?? [status, 'neutral']; return <Badge tone={tone}>{text}</Badge>; };

const HEALTH_TONE: Record<string, 'green' | 'amber' | 'red' | 'neutral'> = {
  'FULLY SUPPORTED': 'green',
  'PARTIALLY SUPPORTED': 'amber',
  'RECORDING UNAVAILABLE': 'red',
  'PERMISSION REQUIRED': 'amber',
  'UPLOAD FAILURE': 'red',
  'DEVICE OFFLINE': 'red',
};
const HealthStatusBadge = ({ status }: { status?: string }) => {
  if (!status) return null;
  return <Badge tone={HEALTH_TONE[status] ?? 'neutral'}>{status}</Badge>;
};

const STATUS_WORDS: Record<string, string> = { signed_out: 'Signed out', disabled: 'Switched off by an admin', unlinked: 'Unlinked' };
function StatusBadge({ d }: { d: Device }) {
  if (d.status === 'active') return d.online ? <Badge tone="green">Online</Badge> : <Badge tone="red">Offline</Badge>;
  return <Badge tone={d.status === 'disabled' ? 'red' : 'neutral'}>{STATUS_WORDS[d.status] ?? d.status}</Badge>;
}

// Permission key, the words when it is allowed, and the words when it is not.
const PERMISSIONS: [string, string, string][] = [
  ['call_log', 'Call logs', 'Call logs: not allowed'], ['audio', 'Audio files', 'Audio files: not allowed'], ['notifications', 'Notifications', 'Notifications: not allowed'],
  ['battery_unrestricted', 'Run in background', 'Run in background: not allowed'], ['folder', 'Recordings folder chosen', 'No recordings folder chosen'],
];
const SOURCE_WORDS: Record<string, string> = { mediastore: "The phone's shared audio library", folder: 'A folder the employee chose', none: 'No recordings found on this phone', '': 'Not reported yet' };
const NETWORK_WORDS: Record<string, string> = { wifi: 'Wi-Fi', mobile: 'Mobile data', none: 'No internet' };
const CHECK_WORDS: Record<string, string> = {
  call_log_permission: 'Call logs permission', audio_permission: 'Audio files permission', notifications: 'Notifications', battery: 'Allowed to run in background',
  dialer_known: 'Phone app recognised', auto_record_confirmed: 'Employee switched on auto-record', test_call_seen: 'Test call seen', recording_found: 'Recording file found',
  recording_uploaded: 'Recording uploaded', server_confirmed: 'CRM confirmed it arrived',
};
const SCENARIOS: [string, string][] = [
  ['incoming_answered', 'Incoming call, answered'], ['incoming_missed', 'Incoming call, missed'], ['outgoing_answered', 'Outgoing call, answered'],
  ['outgoing_unanswered', 'Outgoing call, not answered'], ['short_call', 'Short call (under 30 seconds)'], ['long_call', 'Long call (10 minutes or more)'],
  ['phone_offline', 'Phone offline during the call'], ['recorded_offline', 'Recording made while offline'], ['upload_after_reconnect', 'Upload after the internet returns'],
  ['duplicate_recording', 'Same recording not stored twice'], ['app_restarted', 'App closed and opened again'], ['phone_restarted', 'Phone restarted'],
  ['logged_out', 'Employee signed out'], ['permissions_revoked', 'A permission was taken away'], ['storage_almost_full', 'Phone storage almost full'],
];

/** The phone's name and model, said once. Phones often name themselves after their own model. */
function phoneName(d: Device) {
  const maker = d.manufacturer ? d.manufacturer.charAt(0).toUpperCase() + d.manufacturer.slice(1) : '';
  const model = [maker, d.model].filter(Boolean).join(' ');
  const name = (d.name || '').trim();
  const same = (a: string, b: string) => a.toLowerCase().replace(/\s+/g, ' ') === b.toLowerCase().replace(/\s+/g, ' ');
  if (!name || same(name, model) || same(name, d.model || '')) return model || name || 'Phone';
  return model ? `${name} · ${model}` : name;
}

const Fact = ({ label, children }: { label: string; children: ReactNode }) => (
  <div className="min-w-0"><dt className="text-xs text-muted">{label}</dt><dd className="truncate text-sm text-ink">{children}</dd></div>
);

// ---------- The app file ----------
function AppCard({ manage }: { manage: boolean }) {
  const toast = useToast();
  const { can } = useAuth();
  const { data, error, loading, reload } = useApi<{ app: AppFile | null }>('/call-app');
  const del = useCallDelete(() => void reload());
  const [open, setOpen] = useState(false);
  const [f, setF] = useState({ name: '', code: '' });
  const [file, setFile] = useState<File | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [problem, setProblem] = useState('');
  const app = data?.app ?? null;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!file) return;
    setProblem('');
    setProgress(0);
    try {
      await uploadWithProgress(`/call-app/apk?${new URLSearchParams({ version_name: f.name.trim(), version_code: f.code.trim() })}`, file, setProgress);
      toast('The Call Sync app file was uploaded.');
      setOpen(false); setFile(null); setF({ name: '', code: '' });
      void reload();
    } catch (err) {
      setProblem((err as Error).message);
    } finally {
      setProgress(null);
    }
  };

  return (
    <Card className="mb-3">
      <CardHeader title="Call Sync app for company phones" hint="Signed-in staff download it here. It holds no passwords or keys."
        action={manage && !open ? <Button size="sm" onClick={() => setOpen(true)}><Upload size={14} />{app ? 'Upload a new version' : 'Upload the app file'}</Button> : undefined} />
      <div className="px-4 pb-4 text-sm">
        {loading ? <div className="skeleton h-10" /> : error ? <LoadError error={error} onRetry={() => void reload()} /> : app ? (
          <div className="flex flex-wrap items-center justify-between gap-3">
            <p className="text-body">
              <span className="font-medium text-ink">Version {app.version_name}</span> (code {app.version_code}) · {fileSize(app.size)} · uploaded {ago(app.uploaded_at)}{app.uploaded_by ? ` by ${app.uploaded_by}` : ''}
            </p>
            <span className="flex items-center gap-1.5">
              <a href="/api/call-app/download" className="inline-flex h-10 items-center gap-1.5 rounded-xl border border-line bg-surface px-3.5 text-sm font-medium text-ink hover:bg-surface-2"><Download size={15} />Download the app</a>
              {can('calls.delete') && <Menu label="More actions for the app file" items={[{ label: 'Delete the app file…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.app(app.version_name) }]} />}
            </span>
          </div>
        ) : (
          <p className="text-body">The app file has not been uploaded yet, so phones cannot download it from the CRM.{manage ? ' Build the app, then upload the APK file here.' : ' Ask an admin to upload it.'}</p>
        )}
        {open && (
          <form onSubmit={submit} className="mt-3 space-y-3 rounded-xl bg-surface-2 p-3">
            <div className="grid gap-3 sm:grid-cols-2">
              <TextField label="Version name" required placeholder="2.0" maxLength={20} value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} />
              <TextField label="Version code" required type="number" min={app ? app.version_code + 1 : 1} placeholder={app ? String(app.version_code + 1) : '2'} value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })}
                hint={app ? `Must be higher than ${app.version_code}.` : 'A whole number that goes up with each version.'} />
            </div>
            <div>
              <label htmlFor="call-app-file" className="mb-1 block text-[13px] font-medium text-body">App file (.apk, up to 80 MB)</label>
              <input id="call-app-file" type="file" accept=".apk,application/vnd.android.package-archive" required onChange={(e) => setFile(e.target.files?.[0] ?? null)} className="block w-full text-sm text-body" />
            </div>
            {problem && <ErrorNote>{problem}</ErrorNote>}
            <div className="flex items-center justify-end gap-2">
              {progress !== null && <span className="mr-auto text-[13px] text-muted tabular-nums">Uploading… {progress}%</span>}
              <Button onClick={() => { setOpen(false); setProblem(''); }} disabled={progress !== null}>Cancel</Button>
              <Button type="submit" variant="primary" busy={progress !== null} disabled={!file}>Upload</Button>
            </div>
          </form>
        )}
      </div>
    </Card>
  );
}

// ---------- One compatibility report ----------
function ReportView({ report, manage, onSaved }: { report: Report; manage: boolean; onSaved: () => void }) {
  const [scenarios, setScenarios] = useState(report.scenarios);
  // What only a person can judge after a working day with the phone. Sent only when changed.
  const [facts, setFacts] = useState({ battery_impact: report.battery_impact ?? '', background_reliability: report.background_reliability ?? '', notes: report.notes ?? '' });
  const [dirty, setDirty] = useState(false);
  const { busy, run } = useAction();
  const change = (key: string, patch: Partial<Scenario>) => { setScenarios((s) => ({ ...s, [key]: { ...s[key], ...patch } })); setDirty(true); };
  const fact = (key: keyof typeof facts, value: string) => { setFacts((f) => ({ ...f, [key]: value })); setDirty(true); };
  const save = async () => {
    const body = Object.fromEntries(SCENARIOS.map(([key]) => [key, { result: scenarios[key]?.result ?? 'not_tested', note: (scenarios[key]?.note ?? '').slice(0, 300) }]));
    const changed = Object.fromEntries((Object.keys(facts) as (keyof typeof facts)[]).filter((k) => facts[k].trim() !== (report[k] ?? '')).map((k) => [k, facts[k].trim()]));
    const ok = await run(() => api.patch(`/call-device-reports/${report.id}`, { scenarios: body, ...changed }), 'Test results saved.');
    if (ok) { setDirty(false); onSaved(); }
  };
  return (
    <div className="rounded-xl border border-line p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-sm font-medium text-ink">{[report.manufacturer, report.model].filter(Boolean).join(' ') || 'Phone'} · Android {report.android_version || '?'}</p>
        <CompatBadge status={report.status} />
      </div>
      <p className="text-[13px] text-muted">
        Tested {dateTime(report.created_at)}{report.user_name ? ` by ${report.user_name}` : ''}. The result is the CRM's own verdict
        {report.claimed_status && report.claimed_status !== report.status ? ` (the phone itself said "${COMPAT[report.claimed_status]?.[0] ?? report.claimed_status}")` : ''}.
      </p>
      <dl className="mt-2 grid grid-cols-2 gap-x-4 gap-y-2 sm:grid-cols-3">
        <Fact label="Phone app (dialer)">{report.dialer_label || report.dialer_package || 'Not known'}</Fact>
        <Fact label="Where recordings were found">{SOURCE_WORDS[report.recording_source] ?? report.recording_source}</Fact>
        <Fact label="Folder">{report.recording_folder || '—'}</Fact>
        <Fact label="File format">{report.recording_format || '—'}</Fact>
        <Fact label="Time to find the file">{report.detection_delay_seconds == null ? '—' : `${report.detection_delay_seconds} seconds`}</Fact>
        <Fact label="Test upload">{report.upload_result === 'ok' ? 'Worked' : report.upload_result === 'failed' ? 'Failed' : report.upload_result === 'skipped' ? 'Skipped' : '—'}</Fact>
      </dl>
      {!!report.checks.length && (
        <ul className="mt-3 grid gap-1 sm:grid-cols-2">
          {report.checks.map((c) => (
            <li key={c.key} className="flex items-start gap-1.5 text-[13px]">
              {c.ok ? <CircleCheck size={15} className="mt-0.5 shrink-0 text-emerald-600" /> : <CircleAlert size={15} className="mt-0.5 shrink-0 text-red-600" />}
              <span><span className="text-ink">{CHECK_WORDS[c.key] ?? c.key}</span>{c.detail && <span className="text-muted"> · {c.detail}</span>}</span>
            </li>
          ))}
        </ul>
      )}
      <p className="mt-3 text-[13px] font-medium text-body">Test scenarios</p>
      <p className="text-xs text-muted">A person marks each one after trying it on the real phone. "Seen by the CRM" is counted from real calls since this test.</p>
      <ul className="mt-1 divide-y divide-line">
        {SCENARIOS.map(([key, label]) => {
          const s = scenarios[key] ?? { result: 'not_tested', note: '', evidence: '' };
          return (
            <li key={key} className="grid items-center gap-2 py-2 sm:grid-cols-[minmax(0,1fr)_9rem_minmax(0,12rem)]">
              <span className="min-w-0 text-sm"><span className="text-ink">{label}</span>{s.evidence && <span className="block text-xs text-muted">Seen by the CRM: {s.evidence}</span>}</span>
              {manage ? (
                <>
                  <Select aria-label={`Result for ${label}`} className="h-9" value={s.result} onChange={(e) => change(key, { result: e.target.value })}>
                    <option value="not_tested">Not tested</option><option value="pass">Passed</option><option value="fail">Failed</option>
                  </Select>
                  <Input aria-label={`Note for ${label}`} className="h-9" placeholder="Note" maxLength={300} value={s.note} onChange={(e) => change(key, { note: e.target.value })} />
                </>
              ) : (
                <>
                  <span>{s.result === 'pass' ? <Badge tone="green">Passed</Badge> : s.result === 'fail' ? <Badge tone="red">Failed</Badge> : <Badge>Not tested</Badge>}</span>
                  <span className="truncate text-[13px] text-muted">{s.note}</span>
                </>
              )}
            </li>
          );
        })}
      </ul>
      <p className="mt-3 text-[13px] font-medium text-body">After a working day with this phone</p>
      {manage ? (
        <div className="mt-1 grid gap-3 sm:grid-cols-2">
          <TextField label="Battery use" hint="For example: about 4% over a working day." maxLength={300} value={facts.battery_impact} onChange={(e) => fact('battery_impact', e.target.value)} />
          <TextField label="Does it keep syncing in the background?" hint="For example: still syncing the next morning without opening the app." maxLength={300} value={facts.background_reliability} onChange={(e) => fact('background_reliability', e.target.value)} />
          <div className="sm:col-span-2"><TextareaField label="Notes" maxLength={2000} value={facts.notes} onChange={(e) => fact('notes', e.target.value)} /></div>
        </div>
      ) : (
        <dl className="mt-1 grid grid-cols-1 gap-x-4 gap-y-2 sm:grid-cols-2">
          <Fact label="Battery use">{report.battery_impact || 'Not written down yet'}</Fact>
          <Fact label="Keeps syncing in the background">{report.background_reliability || 'Not written down yet'}</Fact>
          {report.notes && <div className="sm:col-span-2"><Fact label="Notes">{report.notes}</Fact></div>}
        </dl>
      )}
      {manage && <div className="mt-2 flex justify-end"><Button size="sm" variant="primary" busy={busy} disabled={!dirty} onClick={() => void save()}>Save test results</Button></div>}
    </div>
  );
}

// ---------- One phone in full ----------
function DeviceDetail({ id, manage, onClose }: { id: number; manage: boolean; onClose: () => void }) {
  const { data, error, loading, reload } = useApi<{ device: Device; history: { user_name: string; assigned_at: string | null; released_at: string | null; status: string }[]; reports: Report[] }>(`/call-devices/${id}`);
  const d = data?.device;
  return (
    <Modal title="Phone details" onClose={onClose} wide>
      {loading ? <ListLoading rows={4} /> : error || !d ? <LoadError error={error} onRetry={() => void reload()} /> : (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center gap-2">
            <p className="font-medium text-ink">{d.name || d.model || 'Phone'} · {d.user_name}</p>
            <StatusBadge d={d} /><HealthStatusBadge status={d.health_status} /><CompatBadge status={d.compat_status} />
          </div>
          <dl className="grid grid-cols-2 gap-x-4 gap-y-2 sm:grid-cols-3">
            <Fact label="Maker and model">{[d.manufacturer, d.model].filter(Boolean).join(' ') || '—'}</Fact>
            <Fact label="Android">{d.android_version || '—'}{d.sdk_int ? ` (level ${d.sdk_int})` : ''}</Fact>
            <Fact label="App version">{d.app_version || '—'}{d.app_version_code ? ` (code ${d.app_version_code})` : ''}</Fact>
            <Fact label="Phone app (dialer)">{d.dialer_label || d.dialer_package || 'Not reported yet'}</Fact>
            <Fact label="Recordings come from">{SOURCE_WORDS[d.recording_source] ?? d.recording_source}</Fact>
            <Fact label={d.recording_folders && d.recording_folders.paths.length > 1 ? 'Recordings folders' : 'Recordings folder'}>
              {d.recording_folders?.paths.length ? d.recording_folders.paths.join(', ') : d.recording_folder || '—'}
            </Fact>
            {d.recording_folders && (
              <Fact label="How the folder was set">{d.recording_folders.method === 'manual' ? 'Chosen by the employee' : 'Found automatically by the app'}</Fact>
            )}
            {d.recording_folders && (
              <Fact label="Newest recording file">
                {d.recording_folders.last_new_file_at ? ago(d.recording_folders.last_new_file_at) : 'None found yet'}
                {d.recording_folders.stale && <span className="block text-[12px] text-amber-800 dark:text-amber-300">No new recordings for 2 days. Is the phone's call recorder on?</span>}
              </Fact>
            )}
            <Fact label="SIM cards synced">{!d.selected_sim || d.selected_sim === 'all' ? 'All SIMs' : `Only SIM ${d.selected_sim}`}{d.sim_slots?.length ? ` (seen: ${d.sim_slots.join(', ')})` : ''}</Fact>
            <Fact label="Private numbers on phone">{(d.private_numbers_count ?? 0) > 0 ? `${d.private_numbers_count} excluded on device` : 'None excluded'}</Fact>
            <Fact label="Free space on the phone">{d.free_storage_mb == null ? 'Not reported yet' : `${d.free_storage_mb.toLocaleString('en-IN')} MB`}</Fact>
            <Fact label="Last call list sync">{d.last_call_sync_at ? ago(d.last_call_sync_at) : 'Never'}</Fact>
            <Fact label="Last recording upload">{d.last_upload_at ? ago(d.last_upload_at) : 'Never'}</Fact>
            <Fact label="Monitoring notice">{d.notice_ack_at ? `Accepted ${dateTime(d.notice_ack_at)}` : 'Not accepted yet'}</Fact>
            <Fact label="Sync rules">{d.policy_current ? 'Up to date' : 'Waiting to pick up the latest rules'}</Fact>
            <Fact label="Compatibility checked">{d.compat_checked_at ? dateTime(d.compat_checked_at) : 'Never'}</Fact>
          </dl>
          {!!d.troubleshooting?.length && (
            <div className="rounded-xl border border-line bg-surface-2 p-3 text-sm">
              <p className="text-[13px] font-medium text-ink">Device setup & troubleshooting guide ({d.health_status || 'Status'})</p>
              <ul className="mt-1 list-disc space-y-1 pl-5 text-[13px] text-body">
                {d.troubleshooting.map((step, idx) => <li key={idx}>{step}</li>)}
              </ul>
            </div>
          )}
          {d.last_error && <ErrorNote>Last problem the phone reported: {d.last_error}</ErrorNote>}
          {!!d.last_failures.length && (
            <div>
              <p className="text-[13px] font-medium text-body">Recordings that failed to upload</p>
              <ul className="mt-1 divide-y divide-line text-sm">
                {d.last_failures.map((f, i) => (
                  <li key={i} className="py-1.5"><span className="block truncate text-ink">{f.filename || 'Unnamed file'}</span><span className="block text-[13px] text-muted">{f.error || 'No reason given'} · tried {f.attempts} {f.attempts === 1 ? 'time' : 'times'}</span></li>
                ))}
              </ul>
            </div>
          )}
          <div>
            <p className="text-[13px] font-medium text-body">Who has had this phone</p>
            <ul className="mt-1 divide-y divide-line text-sm">
              {data.history.map((h, i) => (
                <li key={i} className="flex flex-wrap items-baseline justify-between gap-2 py-1.5">
                  <span className="font-medium text-ink">{h.user_name}</span>
                  <span className="text-[13px] text-muted">{h.assigned_at ? dateTime(h.assigned_at) : '?'} to {h.released_at ? dateTime(h.released_at) : 'now'}{h.status !== 'active' ? ` · ${STATUS_WORDS[h.status] ?? h.status}` : ''}</span>
                </li>
              ))}
            </ul>
          </div>
          <div>
            <p className="mb-1 text-[13px] font-medium text-body">Compatibility reports</p>
            {data.reports.length
              ? <div className="space-y-3">{data.reports.map((r) => <ReportView key={r.id} report={r} manage={manage} onSaved={() => void reload()} />)}</div>
              : <p className="text-sm text-muted">No test has been run on this phone yet. The employee runs the setup test call inside the Call Sync app, and the result shows here.</p>}
          </div>
        </div>
      )}
    </Modal>
  );
}

function ReassignModal({ device, onClose, onDone }: { device: Device; onClose: () => void; onDone: () => void }) {
  const { data, error, loading } = useApi<{ users: { id: number; name: string; role: string }[] }>('/directory');
  const [userId, setUserId] = useState('');
  const { busy, run } = useAction();
  const people = (data?.users ?? []).filter((u) => u.id !== device.user_id);
  const submit = async () => {
    const name = people.find((u) => String(u.id) === userId)?.name ?? 'the new person';
    const ok = await run(() => api.post(`/call-devices/${device.id}/reassign`, { user_id: Number(userId) }), `Phone handed to ${name}.`);
    if (ok) onDone();
  };
  return (
    <Modal title="Give this phone to someone else" onClose={onClose}>
      <div className="space-y-3">
        <p className="text-sm text-body">
          <span className="font-medium text-ink">{device.name || device.model || 'This phone'}</span> is with {device.user_name}. It keeps working with no new sign-in.
          Calls made before now stay with {device.user_name}. New calls belong to the person you choose, who will see the monitoring notice on the phone.
        </p>
        {error ? <ErrorNote>{error}</ErrorNote> : (
          <SelectField label="New employee" value={userId} disabled={loading} onChange={(e) => setUserId(e.target.value)}>
            <option value="">{loading ? 'Loading…' : 'Choose a person'}</option>
            {people.map((u) => <option key={u.id} value={u.id}>{u.name}</option>)}
          </SelectField>
        )}
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" busy={busy} disabled={!userId} onClick={() => void submit()}>Hand over the phone</Button>
        </div>
      </div>
    </Modal>
  );
}

const CONFIRM: Record<'disable' | 'unlink', { title: string; button: string; text: (d: Device) => string; done: string }> = {
  disable: {
    title: 'Switch off this phone?', button: 'Switch off',
    text: (d) => `${d.name || d.model || 'This phone'} (${d.user_name}) stops syncing at once. Nobody can sign in to the Call Sync app on it until you allow it again. Nothing on the phone is deleted.`,
    done: 'Phone switched off.',
  },
  unlink: {
    title: 'Unlink this phone?', button: 'Unlink',
    text: (d) => `${d.name || d.model || 'This phone'} is signed out and no longer belongs to ${d.user_name}. Any employee can sign in on it afterwards. Calls already synced stay with ${d.user_name}.`,
    done: 'Phone unlinked.',
  },
};

// ---------- The tab ----------
type Health = 'in_use' | 'offline' | 'waiting' | 'failed' | 'other' | 'all';
const HEALTH: Record<Health, (d: Device) => boolean> = {
  in_use: (d) => d.status === 'active', offline: (d) => d.status === 'active' && !d.online, waiting: (d) => d.status === 'active' && d.queue_pending > 0,
  failed: (d) => d.status === 'active' && d.queue_failed > 0, other: (d) => d.status !== 'active', all: () => true,
};

export function PhonesTab({ p }: { p: CallParams }) {
  const { can } = useAuth();
  const manage = can('recording.manage');
  const { data, error, loading, reload } = useApi<{ devices: Device[] }>('/call-devices');
  useReloadOnChange(reload);
  const { busy, run } = useAction();
  const [detail, setDetail] = useState<number | null>(null);
  const [reassign, setReassign] = useState<Device | null>(null);
  const [confirm, setConfirm] = useState<{ action: 'disable' | 'unlink'; device: Device } | null>(null);
  const [deleting, setDeleting] = useState<Device | null>(null);
  const canDelete = can('calls.delete');
  const health = ((p.get('health') || 'in_use') in HEALTH ? p.get('health') || 'in_use' : 'in_use') as Health;
  const devices = data?.devices ?? [];
  const shown = devices.filter(HEALTH[health]);
  const count = (h: Health) => devices.filter(HEALTH[h]).length;

  const act = async (device: Device, action: 'disable' | 'unlink' | 'enable', done: string) => {
    const ok = await run(() => api.post(`/call-devices/${device.id}/${action}`), done);
    if (ok) { setConfirm(null); void reload(); }
  };

  return (
    <>
      <AppCard manage={manage} />
      {loading && !data ? <Card><ListLoading /></Card> : error || !data ? <Card><LoadError error={error} onRetry={() => void reload()} /></Card> : !devices.length ? (
        <Card>
          <Empty title="No company phone has signed in yet">
            A phone shows here after an employee signs in to the Call Sync app on it.
            <SetupSteps steps={[
              manage ? 'Upload the Call Sync app file above.' : 'Ask an admin to upload the Call Sync app file above.',
              'On the company phone, open this CRM in the browser, sign in, come to this tab and tap "Download the app". Install it.',
              "Open the app and sign in with that employee's CRM email and password. One phone belongs to one employee.",
              "Follow the app's steps: allow the permissions, switch on auto-record in the phone's own Phone app, and make the test call.",
            ]} />
          </Empty>
        </Card>
      ) : (
        <>
          <CountTabs label="Which phones" value={health} onChange={(v) => p.set({ health: v === 'in_use' ? '' : v })} tabs={[
            { value: 'in_use', label: 'Signed in', count: count('in_use') }, { value: 'offline', label: 'Offline', count: count('offline') },
            { value: 'waiting', label: 'Uploads waiting', count: count('waiting') }, { value: 'failed', label: 'Uploads failed', count: count('failed') },
            { value: 'other', label: 'Not signed in', count: count('other') }, { value: 'all', label: 'All', count: devices.length },
          ]} />
          <p className="mb-3 text-[13px] text-muted">Battery, network, queue and permissions are what each phone last reported. A phone reports when it syncs, about every 15 minutes.</p>
          {!shown.length ? <Card><Empty title="No phones in this group" /></Card> : (
            <div className="grid gap-3 lg:grid-cols-2">
              {shown.map((d) => {
                const active = d.status === 'active';
                const permissions = d.permissions ?? {};
                const reported = Object.keys(permissions).length > 0;
                // A phone still on the first app version sends no battery, network, dialer or permissions.
                const oldApp = !reported && d.battery_percent == null && !NETWORK_WORDS[d.network] && !d.dialer_label && !d.dialer_package;
                const sameOwner = active ? devices.filter((x) => x.status === 'active' && x.user_id === d.user_id).length : 1;
                return (
                  <Card key={d.id} className="p-4">
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div className="flex min-w-0 items-start gap-2.5">
                        <span className="relative mt-0.5 shrink-0 text-muted"><Smartphone size={20} /><span className="absolute -right-1 -bottom-0.5" aria-hidden="true"><StatusDot tone={active ? (d.online ? 'ok' : 'danger') : 'muted'} /></span></span>
                        <div className="min-w-0">
                          <p className="truncate font-medium text-ink">{d.user_name}</p>
                          <p className="truncate text-[13px] text-muted">{phoneName(d)}</p>
                        </div>
                      </div>
                      <div className="flex flex-wrap items-center gap-1.5"><StatusBadge d={d} /><HealthStatusBadge status={d.health_status} /><CompatBadge status={d.compat_status} /></div>
                    </div>
                    <dl className="mt-3 grid grid-cols-2 gap-x-4 gap-y-2 sm:grid-cols-3">
                      <Fact label="Last seen">{d.last_seen_at ? ago(d.last_seen_at) : 'Never'}</Fact>
                      {!oldApp && (
                        <Fact label="Battery">
                          {d.battery_percent == null ? 'Not reported' : (
                            <span className="inline-flex items-center gap-1">{d.charging ? <BatteryCharging size={15} className="text-emerald-600" /> : <BatteryMedium size={15} className={cx(d.battery_percent < 20 ? 'text-red-600' : 'text-muted')} />}{d.battery_percent}%{d.charging ? ', charging' : ''}</span>
                          )}
                          {d.battery_percent != null && <Progress value={d.battery_percent} size="sm" tone={d.battery_percent < 20 ? 'danger' : 'ok'} label={`Battery ${d.battery_percent} percent`} />}
                        </Fact>
                      )}
                      {!oldApp && <Fact label="Network">{NETWORK_WORDS[d.network] ?? 'Not reported'}</Fact>}
                      <Fact label="Android">{d.android_version || '—'}</Fact>
                      {!oldApp && <Fact label="Phone app (dialer)">{d.dialer_label || d.dialer_package || 'Not reported'}</Fact>}
                      <Fact label="Call Sync app">{d.app_version || '—'}</Fact>
                      <Fact label="Today">{d.calls_today} {d.calls_today === 1 ? 'call' : 'calls'} · {d.uploads_today} {d.uploads_today === 1 ? 'recording' : 'recordings'}</Fact>
                      <Fact label="Waiting on the phone">{d.queue_calls} {d.queue_calls === 1 ? 'call' : 'calls'} · {d.queue_pending} {d.queue_pending === 1 ? 'recording' : 'recordings'}</Fact>
                      <Fact label="Failed uploads"><span className={cx(d.queue_failed > 0 && 'font-medium text-red-700 dark:text-red-400')}>{d.queue_failed}</span></Fact>
                      {!oldApp && <Fact label="SIM & privacy">{!d.selected_sim || d.selected_sim === 'all' ? 'All SIMs' : `Only SIM ${d.selected_sim}`}{(d.private_numbers_count ?? 0) > 0 ? ` · ${d.private_numbers_count} private` : ''}</Fact>}
                    </dl>
                    <div className="mt-3 flex flex-wrap gap-1.5">
                      {reported
                        ? PERMISSIONS.filter(([key]) => key in permissions).map(([key, yes, no]) => (
                          <Badge key={key} tone={permissions[key] ? 'green' : key === 'folder' ? 'neutral' : 'amber'}>{permissions[key] ? <CircleCheck size={12} /> : <CircleAlert size={12} />}{permissions[key] ? yes : no}</Badge>
                        ))
                        : oldApp
                          ? <span className="inline-flex items-start gap-1.5 text-[13px] text-amber-800 dark:text-amber-300"><CircleAlert size={14} className="mt-0.5 shrink-0" />Old app version. Update the Call Sync app on this phone to see battery, network and permissions.</span>
                          : <span className="text-[13px] text-muted">Permissions not reported yet. They show after the phone's next sync.</span>}
                    </div>
                    {sameOwner > 1 && (
                      <p className="mt-2 text-[13px] text-amber-800 dark:text-amber-300">
                        {d.user_name} has {sameOwner} phones signed in. One phone should belong to one employee{manage ? ': unlink the ones not in use, or give them to the right person.' : '.'}
                      </p>
                    )}
                    {d.last_error && <p className="mt-2 text-[13px] text-red-700 dark:text-red-400">Last problem: {d.last_error}</p>}
                    <div className="mt-3 flex flex-wrap gap-2 border-t border-line pt-3">
                      <Button size="sm" onClick={() => setDetail(d.id)}>Details and tests</Button>
                      {manage && active && <Button size="sm" onClick={() => setReassign(d)}>Give to someone else</Button>}
                      {manage && d.status === 'disabled' && <Button size="sm" variant="primary" busy={busy} onClick={() => void act(d, 'enable', 'Sign-in is allowed again. The employee signs in on the phone.')}>Allow again</Button>}
                      {manage && d.status !== 'unlinked' && <Button size="sm" onClick={() => setConfirm({ action: 'unlink', device: d })}>Unlink</Button>}
                      {manage && d.status !== 'disabled' && <Button size="sm" variant="ghost" className="text-red-700 dark:text-red-400" onClick={() => setConfirm({ action: 'disable', device: d })}>Switch off</Button>}
                      {canDelete && <Menu label="More actions for this phone" items={[{ label: 'Delete this phone…', icon: <Trash2 size={16} />, danger: true, onClick: () => setDeleting(d) }]} />}
                    </div>
                  </Card>
                );
              })}
            </div>
          )}
        </>
      )}

      {detail !== null && <DeviceDetail id={detail} manage={manage} onClose={() => setDetail(null)} />}
      {deleting && <DeletePhoneModal device={deleting} onClose={() => setDeleting(null)} onDone={() => void reload()} />}
      {reassign && <ReassignModal device={reassign} onClose={() => setReassign(null)} onDone={() => { setReassign(null); void reload(); }} />}
      {confirm && (
        <Modal title={CONFIRM[confirm.action].title} onClose={() => setConfirm(null)}>
          <p className="text-sm text-body">{CONFIRM[confirm.action].text(confirm.device)}</p>
          <div className="mt-4 flex justify-end gap-2">
            <Button onClick={() => setConfirm(null)}>Cancel</Button>
            <Button variant="danger" busy={busy} onClick={() => void act(confirm.device, confirm.action, CONFIRM[confirm.action].done)}>{CONFIRM[confirm.action].button}</Button>
          </div>
        </Modal>
      )}
    </>
  );
}
