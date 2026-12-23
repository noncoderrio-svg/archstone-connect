import { Bell, BellRing, CalendarDays, Check, History, KeyRound, PhoneCall, ShieldCheck, Smartphone, UserRound } from 'lucide-react';
import { useSearchParams } from 'react-router-dom';
import { ALERT_KINDS } from '../../../shared/domain.ts';
import { MySounds } from '../components/SoundSettings.tsx';
import { MyClaudeConnection } from '../components/ClaudeConnector.tsx';
import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { ROLE_LABELS } from '../../../shared/domain.ts';
import { Page } from '../components/Layout.tsx';
import { type Accent, Badge, Button, Card, ErrorNote, IconChip, Modal, Notice, PageHeader, Ring, Spinner, TextField, useAction, useToast } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { type CallSyncInfo, useAuth } from '../lib/auth.tsx';
import { inAndroidApp, phonePermissions, registerDevice } from '../lib/device.ts';
import { enableWebPush, webPushSupported } from '../lib/install.ts';
import { dateTime } from '../lib/format.ts';
import { SPOKEN_LABELS, type SpokenKey } from '../../../shared/spokenAlerts.ts';
import { setSpokenOnDevice, spokenOnDevice, testSpokenAlert } from '../lib/spokenAlerts.ts';
import { voiceSupport } from '../lib/voice.ts';

function Section({ id, icon, tone = 'brand', title, hint, status, children }: { id?: string; icon: ReactNode; tone?: Accent; title: string; hint: string; status?: ReactNode; children?: ReactNode }) {
  return (
    <Card id={id} tone={tone} className="scroll-mt-20 p-4">
      <div className="flex items-start gap-3">
        <IconChip icon={icon} tone={tone} />
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center justify-between gap-2"><h2 className="text-[15px] font-semibold">{title}</h2>{status}</div>
          <p className="text-sm text-muted">{hint}</p>
          {children && <div className="mt-3">{children}</div>}
        </div>
      </div>
    </Card>
  );
}

/** Used on the account page, and as a forced step for admins on a live system. */
/**
 * Shown to an admin who is blocked because the company rule requires two-factor login: instead of setting it up,
 * they can make it optional for admins. Their password is checked again, and the change is in the audit log.
 */
export function MakeTwoFactorOptional({ onDone }: { onDone: () => void }) {
  const [open, setOpen] = useState(false);
  const [password, setPassword] = useState('');
  const { busy, run } = useAction();
  if (!open) return <button className="mt-4 w-full text-sm font-medium text-brand-ink underline" onClick={() => setOpen(true)}>Make two-factor optional for admins instead</button>;
  const save = async () => {
    if (await run(() => api.put('/security/admin-2fa', { required: false, password }), 'Two-factor login is now optional for admins')) onDone();
  };
  return (
    <Card className="mt-4 space-y-3 p-4 text-left">
      <Notice>Admin accounts will be protected by a password only. If an admin's password leaks, someone could take over the whole CRM.</Notice>
      <TextField label="Your login password" type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />
      <div className="flex flex-wrap gap-2">
        <Button variant="primary" busy={busy} disabled={!password} onClick={save}>Yes, make it optional</Button>
        <Button onClick={() => { setOpen(false); setPassword(''); }}>Cancel</Button>
      </div>
      <p className="text-[13px] text-muted">You can turn the rule back on in Settings, Data and security, Security.</p>
    </Card>
  );
}

export function TwoFactorSetup({ onDone }: { onDone: () => void }) {
  const [setup, setSetup] = useState<{ secret: string; qr: string } | null>(null);
  const [code, setCode] = useState('');
  const [recovery, setRecovery] = useState<string[]>([]);
  const { busy, run } = useAction();
  const toast = useToast();

  const start = async () => setSetup((await run(() => api.post('/account/2fa/start'))) ?? null);
  const enable = async (e: FormEvent) => {
    e.preventDefault();
    const r = await run(() => api.post('/account/2fa/enable', { code }));
    if (r) setRecovery(r.recovery_codes);
  };

  if (recovery.length) {
    return (
      <div className="space-y-3">
        <Notice>Save these recovery codes somewhere private. Each works once if you lose your phone. They will not be shown again.</Notice>
        <div className="grid grid-cols-2 gap-1 rounded-lg bg-surface-2 p-3 font-mono text-sm text-ink">{recovery.map((c) => <span key={c}>{c}</span>)}</div>
        <div className="flex gap-2">
          <Button onClick={async () => { await navigator.clipboard.writeText(recovery.join('\n')); toast('Copied'); }}>Copy</Button>
          <Button variant="primary" onClick={onDone}>I have saved them</Button>
        </div>
      </div>
    );
  }
  if (!setup) return <Button variant="primary" busy={busy} onClick={start}>Set up two-factor login</Button>;
  return (
    <form onSubmit={enable} className="space-y-3">
      <p className="text-sm">Scan this with Google Authenticator or a similar app, then enter the 6-digit code it shows.</p>
      <img src={setup.qr} alt="Two-factor QR code" width={180} height={180} className="rounded-lg border border-line bg-white" />
      <p className="text-xs break-all text-muted">Or enter this key: {setup.secret}</p>
      <TextField label="6-digit code" inputMode="numeric" maxLength={6} required value={code} onChange={(e) => setCode(e.target.value)} />
      <Button type="submit" variant="primary" busy={busy}>Turn on</Button>
    </form>
  );
}

interface SpokenPrefs { enabled: boolean; kinds?: Partial<Record<SpokenKey, boolean>> }
interface Prefs { push: Record<string, boolean>; whatsapp: Record<string, boolean>; spoken?: SpokenPrefs }
interface SpokenCompany { enabled: boolean; allowed: boolean }

/** Spoken alert kinds in plain words, grouped. Every key here must be a SpokenKey. */
const SPOKEN_GROUPS: { title: string; kinds: SpokenKey[] }[] = [
  { title: 'Leads', kinds: ['new_lead', 'hot_lead', 'response_due', 'missed_call'] },
  { title: 'Follow-ups and visits', kinds: ['followup_due', 'followup_overdue', 'team_overdue', 'site_visit'] },
  { title: 'Messages', kinds: ['staff_message', 'whatsapp'] },
  { title: 'Approvals and other', kinds: ['approval', 'ai_change', 'ai_job', 'payment_overdue', 'security'] },
];

/** Read new alerts aloud while this tab is open. Saved with the other alert choices. */
function SpokenChoices({ value, onChange, company }: { value: SpokenPrefs; onChange: (v: SpokenPrefs) => void; company?: SpokenCompany }) {
  const toast = useToast();
  const [device, setDevice] = useState(spokenOnDevice);
  const support = voiceSupport();
  const app = inAndroidApp();
  const kinds = value.kinds ?? {};
  const companyOff = company ? !company.enabled : false;
  const notAllowed = company ? company.enabled && !company.allowed : false;
  return (
    <div className="mt-4 space-y-2 border-t border-line pt-3">
      <p className="text-[14px] font-semibold text-ink">Spoken alerts</p>
      <p className="text-[13px] text-muted">
        A short fixed sentence such as &quot;You have a new lead.&quot; is read aloud when an alert arrives. It never reads a customer&apos;s name, a number or a message.
        It works only while the CRM is open in this browser tab, not in the Android app and not in a closed tab.
      </p>
      {companyOff && <Notice>Your company has not turned on spoken alerts.</Notice>}
      {notAllowed && <Notice>Your company has not turned on spoken alerts for you.</Notice>}
      {app && <Notice>Spoken alerts do not work in the Android app. Open the CRM in Chrome to use them.</Notice>}
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" className="accent-[var(--brand)]" checked={value.enabled === true} onChange={(e) => onChange({ ...value, enabled: e.target.checked })} />
        Read new alerts aloud
      </label>
      {value.enabled && (
        <div className="grid gap-3 sm:grid-cols-2">
          {SPOKEN_GROUPS.map((g) => (
            <fieldset key={g.title} className="space-y-1">
              <legend className="text-[13px] font-medium text-ink">{g.title}</legend>
              {g.kinds.map((key) => (
                <label key={key} className="flex items-center gap-2 text-sm">
                  <input type="checkbox" className="accent-[var(--brand)]" checked={kinds[key] !== false}
                    onChange={(e) => onChange({ ...value, kinds: { ...kinds, [key]: e.target.checked } })} />
                  {SPOKEN_LABELS[key]}
                </label>
              ))}
            </fieldset>
          ))}
        </div>
      )}
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" className="accent-[var(--brand)]" checked={device} onChange={(e) => { setDevice(e.target.checked); setSpokenOnDevice(e.target.checked); }} />
        Speak on this device
      </label>
      <p className="text-xs text-muted">This switch is kept on this device only, and takes effect straight away.</p>
      <Button size="sm" disabled={!support.tts || app} onClick={() => testSpokenAlert(undefined, () => toast('This device could not read the alert aloud. Check its volume and voices.', true))}>Test</Button>
      {!support.tts && !app && <p className="text-xs text-muted">This browser cannot read text aloud.</p>}
    </div>
  );
}

function AlertChoices({ prefs, hasPhone, spokenCompany }: { prefs: Prefs; hasPhone: boolean; spokenCompany?: SpokenCompany }) {
  const [f, setF] = useState<Prefs>({ ...prefs, spoken: prefs.spoken ?? { enabled: false } });
  const { busy, run } = useAction();
  const toast = useToast();
  const flip = (channel: 'push' | 'whatsapp', key: string, on: boolean) => setF((s) => ({ ...s, [channel]: { ...s[channel], [key]: on } }));
  const sendTest = async () => {
    const r = await run(() => api.post('/account/alerts/test'));
    if (!r) return;
    const web = r.phone.web ?? { devices: 0, sent: 0, error: '' };
    const appSent = r.firebase_ready && r.phone.sent > 0;
    if (web.sent || appSent) toast(`Sent to ${web.sent + (appSent ? r.phone.sent : 0)} of your devices. It should appear in a few seconds.`);
    else if (web.devices) toast(`The notification could not be delivered. ${web.error}`, true);
    else if (r.firebase_ready && r.phone.devices) toast(`The phone alert failed. ${r.phone.error}`, true);
    else toast('Test is in the bell, but notifications are not on for any of your devices. Use "Turn on for this device" under Phone notifications.', true);
  };
  return (
    <Section id="notifications" tone="info" icon={<BellRing size={20} />} title="My alerts" hint="Choose how you hear about new leads and follow-ups. Your administrator sets quiet hours and reminder timing.">
      <table className="w-full text-sm">
        <thead><tr className="text-left text-[13px] text-muted"><th className="py-1 font-medium">Alert</th><th className="px-2 py-1 text-center font-medium">Phone</th><th className="px-2 py-1 text-center font-medium">WhatsApp</th></tr></thead>
        <tbody className="divide-y divide-line">
          {ALERT_KINDS.map((k) => (
            <tr key={k.key}>
              <td className="py-1.5">{k.label}</td>
              <td className="px-2 text-center"><input type="checkbox" aria-label={`${k.label} on phone`} className="accent-[var(--brand)]" checked={f.push[k.key] !== false} onChange={(e) => flip('push', k.key, e.target.checked)} /></td>
              <td className="px-2 text-center"><input type="checkbox" aria-label={`${k.label} on WhatsApp`} className="accent-[var(--brand)]" disabled={k.key === 'team'} checked={k.key !== 'team' && f.whatsapp[k.key] !== false} onChange={(e) => flip('whatsapp', k.key, e.target.checked)} /></td>
            </tr>
          ))}
        </tbody>
      </table>
      {!hasPhone && <p className="mt-1 text-[13px] text-muted">Ask your administrator to add your mobile number to get WhatsApp alerts.</p>}
      <SpokenChoices value={f.spoken ?? { enabled: false }} onChange={(spoken) => setF((x) => ({ ...x, spoken }))} company={spokenCompany} />
      <div className="mt-3 flex gap-2">
        <Button variant="primary" busy={busy} onClick={() => run(() => api.put('/account/alerts', f), 'Alert choices saved')}>Save</Button>
        <Button busy={busy} onClick={sendTest}>Send test alert</Button>
      </div>
    </Section>
  );
}

const hourLabel = (hour: number) => `${hour % 12 || 12}:00 ${hour % 24 < 12 ? 'AM' : 'PM'}`;

/** Alerts held by quiet hours are not sent later, so people need to know the window. */
function QuietNote({ quiet }: { quiet: { now: boolean; start: number; end: number } }) {
  if (!quiet.now) return null;
  return <Notice>Quiet hours are on until {hourLabel(quiet.end)}. Alerts until then stay in the bell and do not reach your phone. The test button still works.</Notice>;
}

const NO_TOKEN = 'This phone has no notification ID from Google yet. Check your internet and Google Play services, then reopen the app.';

function AppPushSection({ ready, devices, reload }: { ready: boolean; devices: number; reload: () => void }) {
  const on = ready && devices > 0;
  const { busy, run } = useAction();
  const connect = () => run(async () => {
    const result = await registerDevice();
    if (result === 'no-token') throw new Error(NO_TOKEN);
    if (result !== 'ok') throw new Error('Could not register this phone. Please try again.');
    reload();
  }, 'This phone is connected');
  return (
    <Section id="notifications" tone="violet" icon={<Bell size={20} />} title="Phone notifications" hint="Get alerts for new leads and approvals, even when the app is closed. No customer details are shown on the lock screen."
      status={<Badge tone={on ? 'green' : 'neutral'}>{on ? 'On' : 'Off'}</Badge>}>
      <p className="text-sm text-muted">
        {!ready ? 'Your administrator has not finished setting up app notifications.'
          : on ? 'This phone is registered. If a test alert does not appear, allow notifications for Archstone Connect in your phone settings and turn off battery saving for the app.'
          : 'This phone is not registered yet.'}
      </p>
      {ready && !on && <Button className="mt-2" busy={busy} onClick={connect}>Connect this phone</Button>}
    </Section>
  );
}

/**
 * App 1.3 and later have call sync built in. This shows whether it is on for this phone, and opens it: the first time,
 * it signs in as you with a one-time code (no password), then shows the company's notice and the set-up steps.
 */
function CallSyncSection() {
  const app = window.ArchstoneApp;
  const { user, callSync } = useAuth();
  const read = () => { try { return JSON.parse(app?.callSyncStatus?.() ?? '{}'); } catch { return {}; } };
  const [status, setStatus] = useState<any>(read);
  const { busy, run } = useAction();
  // Back from the call sync screens: show the new state.
  useEffect(() => {
    const again = () => { if (!document.hidden) setStatus(read()); };
    document.addEventListener('visibilitychange', again);
    return () => document.removeEventListener('visibilitychange', again);
  }, []);
  const open = () => run(async () => {
    if (status.signed_in) { app?.openCallSync?.('', ''); return; }
    const r = await api.post('/mobile-app/call-sync-code', {});
    app?.openCallSync?.(r.code, r.server);
  });
  const on = Boolean(status.signed_in) && !status.waiting_for_notice;
  if (status.available === false) {
    return (
      <Section id="call-sync" tone="muted" icon={<PhoneCall size={20} />} title="Call sync on this phone"
        hint={status.reason === 'android'
          ? 'Call sync needs Android 8 or later. This phone is older, so calls are not sent automatically from it.'
          : 'Call sync built into this app works with the company CRM address only. Ask your admin for help.'}
        status={<Badge tone="neutral">Not available</Badge>} />
    );
  }
  return (
    <Section id="call-sync" tone="ok" icon={<PhoneCall size={20} />} title="Call sync on this phone"
      hint="Sends this phone's calls, and the recordings your phone's own dialer makes, to the CRM automatically. Call sync does not record anything itself."
      status={<Badge tone={on ? 'green' : status.signed_in ? 'amber' : 'neutral'}>{on ? 'On' : status.signed_in ? 'Needs you' : 'Off'}</Badge>}>
      <p className="text-sm text-muted">
        {on ? `On, as ${status.name || 'you'}. Nothing to do: it runs by itself.`
          : status.signed_in ? 'Read and accept the company notice to start.'
          : 'Turn it on once. You will not need your password again.'}
      </p>
      <Button className="mt-2" variant={on ? 'secondary' : 'primary'} busy={busy} onClick={open}>{on ? 'Open call sync' : status.signed_in ? 'Finish setting up' : 'Turn on call sync'}</Button>
      <RecordingsControls admin={user?.role === 'admin'} callSync={callSync} />
      {status.separate_app && (
        <p className="mt-2 text-xs text-warn-ink">
          {on ? 'The separate "CRM Call Sync" app is still on this phone. Uninstall it now: this app does its job.'
            : 'The separate "CRM Call Sync" app is on this phone. Turn this on first, then uninstall the separate app.'}
        </p>
      )}
    </Section>
  );
}

/**
 * Android app 1.6+: call recordings set-up and "Test call recording". Employees only (admins are never synced or recorded),
 * and only when call sync applies to this person. The app's own screens check the same again.
 */
function RecordingsControls({ admin, callSync }: { admin: boolean; callSync?: CallSyncInfo }) {
  const app = window.ArchstoneApp;
  if (admin || !callSync?.applies || !app?.openRecordings) return null;
  if (!callSync.recordings_for_me) {
    return <p className="mt-2 text-xs text-muted">Recording upload is off.{callSync.recordings_reason ? ` ${callSync.recordings_reason}` : ''}</p>;
  }
  return (
    <div className="mt-2 flex flex-wrap gap-2">
      <Button variant="secondary" onClick={() => app.openRecordings?.()}>Recordings setup</Button>
      {app.openRecordingCheck && <Button variant="secondary" onClick={() => app.openRecordingCheck?.()}>Test recordings</Button>}
    </div>
  );
}

/** Android app 1.6+: what this phone allows the app to do (notifications, alarms, battery...), with a fix for each. */
function PhonePermissionsSection() {
  const app = window.ArchstoneApp;
  const [status, setStatus] = useState(phonePermissions);
  // Back from Android's settings pages: show the new state.
  useEffect(() => {
    const again = () => { if (!document.hidden) setStatus(phonePermissions()); };
    document.addEventListener('visibilitychange', again);
    return () => document.removeEventListener('visibilitychange', again);
  }, []);
  if (!status) return null;
  const missing = status.items.filter((i) => !i.granted && !i.optional).length;
  return (
    <Section id="phone-permissions" tone={missing ? 'warn' : 'ok'} icon={<Smartphone size={20} />} title="Phone permissions"
      hint="What this phone lets the app do, so alerts ring on time and call sync keeps working. You can change these at any time."
      status={<Badge tone={missing ? 'amber' : 'green'}>{missing ? `${missing} to allow` : 'All set'}</Badge>}>
      {status.items.length > 0 && (
        <ul className="divide-y divide-line text-sm">
          {status.items.map((item) => (
            <li key={item.id} className="flex items-center justify-between gap-3 py-2">
              <div className="min-w-0">
                <div className="font-medium">{item.title}{item.optional ? <span className="ml-1 text-xs text-muted">(optional)</span> : null}</div>
                {item.why && <div className="text-xs text-muted">{item.why}</div>}
              </div>
              {item.granted
                ? <Badge tone="green">Allowed</Badge>
                : item.optional
                  ? <Button variant="secondary" onClick={() => app?.fixPermission?.(item.id)}>Allow</Button>
                  : <Button variant="primary" onClick={() => app?.fixPermission?.(item.id)}>Fix</Button>}
            </li>
          ))}
        </ul>
      )}
      <Button className="mt-2" variant="secondary" onClick={() => app?.openPermissions?.()}>Check phone permissions</Button>
    </Section>
  );
}

function PushSection({ enabled, publicKey, onChange }: { enabled: boolean; publicKey: string; onChange: () => void }) {
  const { busy, run } = useAction();
  const supported = webPushSupported();

  const turnOn = () => run(async () => {
    await enableWebPush(publicKey, (sub) => api.post('/account/push', sub));
    onChange();
  }, 'Notifications are on for this device');

  const turnOff = () => run(async () => {
    const registration = await navigator.serviceWorker.ready;
    const sub = await registration.pushManager.getSubscription();
    if (sub) {
      await api.post('/account/push/remove', { endpoint: sub.endpoint });
      await sub.unsubscribe();
    }
    onChange();
  }, 'Notifications are off');

  return (
    <Section id="notifications" tone="violet" icon={<Bell size={20} />} title="Phone notifications" hint="Get alerts for new leads and approvals, even when the app is closed. No customer details are shown on the lock screen."
      status={<Badge tone={enabled ? 'green' : 'neutral'}>{enabled ? 'On' : 'Off'}</Badge>}>
      {supported
        ? <Button busy={busy} onClick={enabled ? turnOff : turnOn}>{enabled ? 'Turn off' : 'Turn on for this device'}</Button>
        : <p className="text-sm text-muted">This browser does not support notifications. Install the app to your home screen first.</p>}
    </Section>
  );
}

export default function Account() {
  const { user, refresh, on } = useAuth();
  const { data, error, loading, reload } = useApi('/account');
  const { data: history } = useApi('/account/logins');
  const [settingUp, setSettingUp] = useState(false);
  const [disabling, setDisabling] = useState(false);
  const [password, setPassword] = useState('');
  const [change, setChange] = useState({ current: '', next: '' });
  const { busy, run } = useAction();
  const google = useAction();
  const pw = useAction();
  const toast = useToast();
  const [params, setParams] = useSearchParams();

  // The server sends people back here with ?google=connected after Google sign-in: say so once, then tidy the address.
  useEffect(() => {
    if (params.get('google') !== 'connected') return;
    toast('Google is connected');
    setParams((p) => { const next = new URLSearchParams(p); next.delete('google'); return next; }, { replace: true });
  }, [params, setParams, toast]);

  // A link to a section (the Android app opens /account#call-sync): scroll there once the page has loaded.
  useEffect(() => {
    if (loading || !data || !location.hash) return;
    const el = document.getElementById(decodeURIComponent(location.hash.slice(1)));
    el?.scrollIntoView({ block: 'start' });
  }, [loading, data]);

  if (loading) return <Spinner />;
  if (error || !data) return <Page><ErrorNote>{error}</ErrorNote></Page>;

  const connectGoogle = async () => {
    const r = await google.run(() => api.get('/google/connect'));
    if (r) location.assign(r.url);
  };
  const disconnectGoogle = async () => {
    await google.run(() => api.post('/google/disconnect'), 'Google disconnected');
    void reload();
  };
  const disable = async () => {
    if (await run(() => api.post('/account/2fa/disable', { password }), 'Two-factor login is off')) {
      setDisabling(false);
      setPassword('');
      void reload();
      void refresh();
    }
  };
  // Setup progress, from what the server already told us.
  const notificationsOn = inAndroidApp() ? Boolean(data.app_push_ready && data.app_devices > 0) : Boolean(data.push_enabled);
  const setupSteps: [string, boolean, string][] = [
    ['Two-factor login', Boolean(data.two_factor), 'two-factor'],
    ['Phone notifications', notificationsOn, 'notifications'],
    ...(data.google_available || data.google_connected ? [['Google account', Boolean(data.google_connected), 'google'] as [string, boolean, string]] : []),
  ];
  const setupDone = setupSteps.filter((x) => x[1]).length;
  const savePassword = async (e: FormEvent) => {
    e.preventDefault();
    if (await pw.run(() => api.post('/auth/password', change), 'Password changed')) setChange({ current: '', next: '' });
  };

  return (
    <Page>
      <PageHeader band icon={<UserRound size={22} />} title="My Account" subtitle={`${user!.name} · ${ROLE_LABELS[user!.role]} · ${user!.email}`} />
      <div className="max-w-2xl space-y-3">
        <Card tone="brand" className="flex items-center gap-4 p-4">
          <Ring value={Math.round((setupDone / setupSteps.length) * 100)} size={64} tone={setupDone === setupSteps.length ? 'ok' : 'brand'} label={`Account setup: ${setupDone} of ${setupSteps.length} done`}>
            <span className="num text-sm font-semibold text-ink">{setupDone}/{setupSteps.length}</span>
          </Ring>
          <div className="min-w-0">
            <h2 className="text-[15px] font-semibold">{setupDone === setupSteps.length ? 'Your account is fully set up' : 'Finish setting up your account'}</h2>
            <ul className="mt-1 flex flex-wrap gap-x-4 gap-y-1 text-[13px]">
              {setupSteps.map(([label, done, anchor]) => (
                <li key={label}><a href={`#${anchor}`} className={`inline-flex min-h-8 items-center gap-1 max-sm:min-h-10 ${done ? 'text-ok-ink' : 'text-muted hover:text-ink'}`}>{done ? <Check size={13} /> : <span className="size-1.5 rounded-full bg-muted" />}{label}</a></li>
              ))}
            </ul>
          </div>
        </Card>

        <Section id="two-factor" tone={data.two_factor ? 'ok' : 'warn'} icon={<ShieldCheck size={20} />} title="Two-factor login" hint="A code from your phone keeps your account safe if your password leaks."
          status={<Badge tone={data.two_factor ? 'green' : 'amber'}>{data.two_factor ? 'On' : 'Off'}</Badge>}>
          {data.two_factor ? (
            <div className="flex flex-wrap items-center gap-3">
              <span className="text-sm text-muted">{data.recovery_left} recovery codes left</span>
              <Button onClick={() => setDisabling(true)}>Turn off</Button>
            </div>
          ) : settingUp
            ? <TwoFactorSetup onDone={() => { setSettingUp(false); void reload(); void refresh(); }} />
            : <Button variant="primary" onClick={() => setSettingUp(true)}>Set up</Button>}
        </Section>

        <AlertChoices prefs={data.alert_prefs} hasPhone={data.has_phone} spokenCompany={data.spoken_company} />
        <MySounds />
        {inAndroidApp()
          ? <AppPushSection ready={data.app_push_ready} devices={data.app_devices} reload={reload} />
          : <PushSection enabled={data.push_enabled} publicKey={data.push_key} onChange={reload} />}
        <QuietNote quiet={data.quiet} />
        {window.ArchstoneApp?.openPermissions && <PhonePermissionsSection />}
        {window.ArchstoneApp?.openCallSync && on('calls') && <CallSyncSection />}

        <Section id="google" tone="info" icon={<CalendarDays size={20} />} title="Google account" hint="Adds your site visits to Calendar, and lets you save contacts and copy documents to Drive."
          status={<Badge tone={data.google_connected ? 'green' : 'neutral'}>{data.google_connected ? 'Connected' : 'Not connected'}</Badge>}>
          {data.google_connected
            ? <div className="flex items-center gap-3"><span className="text-sm">{data.google_email}</span><Button busy={google.busy} onClick={disconnectGoogle}>Disconnect</Button></div>
            : data.google_available
              ? <Button busy={google.busy} onClick={connectGoogle}>Connect Google</Button>
              : <p className="text-sm text-muted">Your administrator needs to add Google keys in Settings first.</p>}
        </Section>

        <MyClaudeConnection />

        <Section id="password" tone="gold" icon={<KeyRound size={20} />} title="Change password" hint="At least 10 characters.">
          <form onSubmit={savePassword} className="grid gap-3 sm:grid-cols-2">
            <TextField label="Current password" type="password" autoComplete="current-password" required value={change.current} onChange={(e) => setChange({ ...change, current: e.target.value })} />
            <TextField label="New password" type="password" autoComplete="new-password" required minLength={10} value={change.next} onChange={(e) => setChange({ ...change, next: e.target.value })} />
            <div><Button type="submit" busy={pw.busy}>Change password</Button></div>
          </form>
        </Section>
        <Card tone="muted" className="p-4">
          <h2 className="flex items-center gap-2 text-[15px] font-semibold"><IconChip icon={<History size={16} />} tone="muted" size="sm" />Sign-in history</h2>
          <p className="mt-1 text-sm text-muted">{history?.sessions ?? 0} active session{history?.sessions === 1 ? '' : 's'}. Report anything you do not recognise.</p>
          <ul className="mt-2 divide-y divide-line text-sm">{history?.logins.map((l: any, i: number) => <li key={`${l.created_at}-${i}`} className="flex justify-between py-1"><span>{dateTime(l.created_at)}</span><span className="text-muted">{l.ip}</span></li>)}</ul>
        </Card>
      </div>
      {disabling && (
        <Modal title="Turn off two-factor login" onClose={() => setDisabling(false)}>
          {data.admin_rule_blocks && (
            <div className="mb-3"><Notice>Right now every admin must use two-factor login. If you turn it off, you will be asked to set it up again before you can work. To stop that, first turn off the rule in Settings, Data and security, Security.</Notice></div>
          )}
          <TextField label="Confirm your password" type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />
          <div className="mt-3 flex justify-end gap-2"><Button onClick={() => setDisabling(false)}>Cancel</Button><Button variant="danger" busy={busy} onClick={disable}>Turn off</Button></div>
        </Modal>
      )}
    </Page>
  );
}
