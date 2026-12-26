import { AuditLog } from '../components/AuditLog.tsx';
import { Bell, CircleCheck, CircleDashed, Cloud, Copy, Plug, Plus, Settings as SettingsIcon, ShieldCheck, Smartphone, Sparkles, Trash2, Workflow } from 'lucide-react';
import { Suspense, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { FEATURES, FEATURE_GROUPS, ROLES, ROLE_LABELS, SOURCES, STAGES, type FeatureDef } from '../../../shared/domain.ts';
import { DatePill, FilterBar, FilterPill, SearchBox, dateBounds, filterRows, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { AdminSounds } from '../components/SoundSettings.tsx';
import { ClaudeConnectorCard } from '../components/ClaudeConnector.tsx';
import { LABEL_COLORS, LabelChip } from '../components/Labels.tsx';
import { Badge, Button, Card, CardHeader, Empty, ErrorNote, IconButton, Input, Modal, Notice, PageHeader, Segmented, Select, SelectField, Spinner, Switch, Tabs, TextField, cx, useAction, useConfirm, useToast } from '../components/ui.tsx';
import { api, uploadWithProgress, useApi } from '../lib/api.ts';
import { dateTime } from '../lib/format.ts';
import { useAuth } from '../lib/auth.tsx';
import { lazyPage } from '../lib/lazy.ts';

const SharedSettings = lazyPage(() => import('../components/shared/SharedSettings.tsx'));

const TABS = ['Features', 'Mobile app', 'Rules', 'Calls and AI', 'Alerts', 'Sounds', 'Workflows', 'Labels', 'Reports', 'Integrations', 'Automations', 'Security', 'Deleted leads', 'Audit log'] as const;

/** The tabs sit in three groups so the row stays short. Which tabs show is still decided by the same admin check. */
const TAB_GROUPS: { label: string; tabs: (typeof TABS)[number][] }[] = [
  { label: 'General', tabs: ['Features', 'Mobile app', 'Rules', 'Labels'] },
  { label: 'Alerts and automation', tabs: ['Calls and AI', 'Alerts', 'Sounds', 'Workflows', 'Automations', 'Reports'] },
  { label: 'Data and security', tabs: ['Integrations', 'Security', 'Deleted leads', 'Audit log'] },
];

const TRIGGERS = [{ value: 'lead_created', label: 'A new lead arrives' }, { value: 'stage_changed', label: 'A lead moves to a stage' }, { value: 'lead_idle', label: 'A lead goes quiet' }];
const ACTIONS = [
  { value: 'create_task', label: 'Create a follow-up' }, { value: 'notify_owner', label: 'Alert the assigned person' }, { value: 'add_label', label: 'Add a label' },
  { value: 'assign_owner', label: 'Assign to someone' }, { value: 'send_template', label: 'Send a WhatsApp template' },
];
const BLANK_RULE = { name: '', enabled: true, trigger: 'lead_created', conditions: {} as any, action: 'create_task', config: {} as any };

function ruleSummary(r: any) {
  const when = r.trigger === 'stage_changed' ? `moves to ${r.conditions.stage}` : r.trigger === 'lead_idle' ? `quiet for ${r.conditions.days} days` : 'arrives';
  const only = [r.conditions.source, r.conditions.temperature].filter(Boolean).join(', ');
  return `When a lead ${when}${only ? ` (${only})` : ''}: ${ACTIONS.find((a) => a.value === r.action)?.label.toLowerCase()}`;
}

function RuleForm({ rule, onClose }: { rule: any; onClose: () => void }) {
  const [f, setF] = useState(rule);
  const { data: t } = useApi('/templates');
  const { data: d } = useApi('/directory');
  const { data: p } = useApi('/projects');
  const { busy, run } = useAction();
  const cond = (k: string, v: unknown) => setF({ ...f, conditions: { ...f.conditions, [k]: v || undefined } });
  const conf = (k: string, v: unknown) => setF({ ...f, config: { ...f.config, [k]: v || undefined } });
  const save = async () => {
    const done = await run(() => (f.id ? api.put(`/workflows/${f.id}`, f) : api.post('/workflows', f)), 'Rule saved');
    if (done) onClose();
  };
  return (
    <Modal title={f.id ? 'Edit rule' : 'New rule'} onClose={onClose}>
      <div className="space-y-3">
        <TextField label="Rule name" required placeholder="e.g. Call new Meta leads in 5 minutes" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} />
        <SelectField label="When" value={f.trigger} onChange={(e) => setF({ ...f, trigger: e.target.value })}>{TRIGGERS.map((x) => <option key={x.value} value={x.value}>{x.label}</option>)}</SelectField>
        {f.trigger === 'stage_changed' && <SelectField label="Stage" value={f.conditions.stage ?? ''} onChange={(e) => cond('stage', e.target.value)}><option value="">Choose</option>{STAGES.map((s) => <option key={s}>{s}</option>)}</SelectField>}
        {f.trigger === 'lead_idle' && <TextField label="Quiet for (days)" type="number" min={1} value={f.conditions.days ?? ''} onChange={(e) => cond('days', Number(e.target.value))} />}
        <div className="grid grid-cols-2 gap-3">
          <SelectField label="Only for source" value={f.conditions.source ?? ''} onChange={(e) => cond('source', e.target.value)}><option value="">Any</option>{SOURCES.map((s) => <option key={s}>{s}</option>)}</SelectField>
          <SelectField label="Only for score" value={f.conditions.temperature ?? ''} onChange={(e) => cond('temperature', e.target.value)}><option value="">Any</option>{['Hot', 'Warm', 'Cold'].map((s) => <option key={s}>{s}</option>)}</SelectField>
          <SelectField label="Only for project" value={f.conditions.project_id ?? ''} onChange={(e) => cond('project_id', Number(e.target.value))}><option value="">Any</option>{p?.projects.map((x: any) => <option key={x.id} value={x.id}>{x.name}</option>)}</SelectField>
        </div>
        <SelectField label="Then" value={f.action} onChange={(e) => setF({ ...f, action: e.target.value, config: {} })}>{ACTIONS.map((x) => <option key={x.value} value={x.value}>{x.label}</option>)}</SelectField>
        {f.action === 'create_task' && (
          <div className="grid grid-cols-2 gap-3">
            <TextField label="Follow-up type" placeholder="Call back" value={f.config.task_type ?? ''} onChange={(e) => conf('task_type', e.target.value)} />
            <TextField label="Due after (minutes)" type="number" min={0} value={f.config.after_minutes ?? ''} onChange={(e) => conf('after_minutes', Number(e.target.value))} />
          </div>
        )}
        {f.action === 'add_label' && <TextField label="Label" value={f.config.label ?? ''} onChange={(e) => conf('label', e.target.value)} />}
        {f.action === 'notify_owner' && <TextField label="Alert text" value={f.config.text ?? ''} onChange={(e) => conf('text', e.target.value)} />}
        {f.action === 'assign_owner' && <SelectField label="Assign to" value={f.config.user_id ?? ''} onChange={(e) => conf('user_id', Number(e.target.value))}><option value="">Choose</option>{d?.users.map((u: any) => <option key={u.id} value={u.id}>{u.name}</option>)}</SelectField>}
        {f.action === 'send_template' && <SelectField label="Template" hint="Consent and MahaRERA checks still apply." value={f.config.template_id ?? ''} onChange={(e) => conf('template_id', Number(e.target.value))}><option value="">Choose</option>{t?.templates.filter((x: any) => x.status === 'approved').map((x: any) => <option key={x.id} value={x.id}>{x.name}</option>)}</SelectField>}
        <div className="flex justify-end gap-2 pt-1"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} disabled={f.name.trim().length < 3} onClick={save}>Save rule</Button></div>
      </div>
    </Modal>
  );
}

function Workflows() {
  const { data, reload } = useApi('/workflows');
  const [editing, setEditing] = useState<any>(null);
  const { run } = useAction();
  const askConfirm = useConfirm();
  if (!data) return <Spinner />;
  const toggle = async (r: any) => { await run(() => api.put(`/workflows/${r.id}`, { ...r, enabled: !r.enabled })); void reload(); };
  const remove = async (r: any) => { if (await askConfirm({ title: `Delete the rule "${r.name}"?`, confirmLabel: 'Delete', danger: true })) { await run(() => api.del(`/workflows/${r.id}`), 'Rule deleted'); void reload(); } };
  return (
    <Card tone="violet" className="max-w-3xl">
      <CardHeader tone="violet" icon={<Workflow size={16} />} title="Workflow rules" hint="If this happens, do that, automatically." action={<Button size="sm" variant="primary" onClick={() => setEditing(BLANK_RULE)}><Plus size={14} />New rule</Button>} />
      {!data.rules.length && <Empty title="No rules yet" art="chart" action={{ label: 'New rule', onClick: () => setEditing(BLANK_RULE) }}>Start with one, such as a follow-up five minutes after every new Meta lead.</Empty>}
      <ul className="divide-y divide-line">
        {data.rules.map((r: any) => (
          <li key={r.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
            <div className="min-w-48 flex-1">
              <p className="font-medium text-ink">{r.name}</p>
              <p className="text-[13px] text-muted">{ruleSummary(r)}</p>
              <p className="text-xs text-muted">Ran {r.runs} {r.runs === 1 ? 'time' : 'times'}{r.last_run_at ? `, last ${dateTime(r.last_run_at)}` : ''}</p>
            </div>
            <Badge tone={r.enabled ? 'green' : 'neutral'}>{r.enabled ? 'On' : 'Off'}</Badge>
            <span className="flex gap-1.5">
              <Button size="sm" onClick={() => toggle(r)}>{r.enabled ? 'Turn off' : 'Turn on'}</Button>
              <Button size="sm" onClick={() => setEditing(r)}>Edit</Button>
              <IconButton label="Delete rule" className="size-8" onClick={() => remove(r)}><Trash2 size={15} /></IconButton>
            </span>
          </li>
        ))}
      </ul>
      {editing && <RuleForm rule={editing} onClose={() => { setEditing(null); void reload(); }} />}
    </Card>
  );
}

/** Company spoken-alert defaults, used when the saved rules are from before spoken alerts existed. */
const SPOKEN_RULE_DEFAULTS = { spoken_enabled: false, spoken_roles: [] as string[], spoken_blocked_users: [] as number[], spoken_min_priority: 'normal', spoken_respect_duty: true };

/** Spoken alerts for the whole company: who may hear them and which alerts are read aloud. */
function SpokenRules({ f, setF }: { f: any; setF: (next: any) => void }) {
  const people = useApi<{ users: { id: number; name: string; role: string; status: string }[] }>('/users');
  const roles: string[] = Array.isArray(f.spoken_roles) ? f.spoken_roles : [];
  const blocked: number[] = Array.isArray(f.spoken_blocked_users) ? f.spoken_blocked_users : [];
  const [pick, setPick] = useState('');
  const toggleRole = (r: string, on: boolean) => setF({ ...f, spoken_roles: on ? [...roles, r] : roles.filter((x) => x !== r) });
  const nameOf = (id: number) => people.data?.users.find((u) => u.id === id)?.name ?? `Person #${id}`;
  const choices = (people.data?.users ?? []).filter((u) => u.status === 'active' && !blocked.includes(u.id));
  return (
    <section className="space-y-3">
      <h2 className="text-[15px] font-semibold">Spoken alerts</h2>
      <p className="text-[13px] text-muted">
        Spoken alerts read a short fixed sentence, never a customer&apos;s name or number. They work only while the CRM is open in a browser tab, not in the Android app and not in a closed tab.
        Each person must also turn them on in their own account.
      </p>
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" className="accent-[var(--brand)]" checked={f.spoken_enabled === true} onChange={(e) => setF({ ...f, spoken_enabled: e.target.checked })} />
        Allow spoken alerts
      </label>
      <fieldset className="space-y-1.5">
        <legend className="text-[13px] font-medium text-ink">Roles that may hear them</legend>
        <p className="text-xs text-muted">None ticked means every role.</p>
        <div className="flex flex-wrap gap-x-4 gap-y-1.5">
          {ROLES.map((r) => (
            <label key={r} className="flex items-center gap-2 text-sm">
              <input type="checkbox" className="accent-[var(--brand)]" checked={roles.includes(r)} onChange={(e) => toggleRole(r, e.target.checked)} />
              {ROLE_LABELS[r]}
            </label>
          ))}
        </div>
      </fieldset>
      <div className="max-w-64">
        <SelectField label="Read aloud" value={f.spoken_min_priority ?? 'normal'} onChange={(e) => setF({ ...f, spoken_min_priority: e.target.value })}>
          <option value="high">Only urgent alerts</option>
          <option value="normal">Urgent and normal alerts</option>
          <option value="low">All alerts, even small ones</option>
        </SelectField>
      </div>
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" className="accent-[var(--brand)]" checked={f.spoken_respect_duty !== false} onChange={(e) => setF({ ...f, spoken_respect_duty: e.target.checked })} />
        Not when off duty
      </label>
      <div className="space-y-1.5">
        <p className="text-[13px] font-medium text-ink">People who never hear spoken alerts</p>
        {blocked.length ? (
          <ul className="flex flex-wrap gap-2">
            {blocked.map((id) => (
              <li key={id} className="flex items-center gap-1 rounded-full border border-line py-0.5 pl-3 pr-1 text-[13px]">
                {nameOf(id)}
                <IconButton label={`Remove ${nameOf(id)}`} onClick={() => setF({ ...f, spoken_blocked_users: blocked.filter((x) => x !== id) })}><Trash2 size={14} /></IconButton>
              </li>
            ))}
          </ul>
        ) : <p className="text-xs text-muted">Nobody.</p>}
        {people.error ? <p className="text-xs text-muted">The team list could not be loaded, so nobody can be added here right now.</p> : (
          <div className="flex flex-wrap items-end gap-2">
            <div className="min-w-52">
              <SelectField label="Add a person" value={pick} onChange={(e) => setPick(e.target.value)}>
                <option value="">Choose a person</option>
                {choices.map((u) => <option key={u.id} value={u.id}>{u.name} · {ROLE_LABELS[u.role as keyof typeof ROLE_LABELS] ?? u.role}</option>)}
              </SelectField>
            </div>
            <Button size="sm" disabled={!pick} onClick={() => { setF({ ...f, spoken_blocked_users: [...blocked, Number(pick)] }); setPick(''); }}><Plus size={14} />Add</Button>
          </div>
        )}
      </div>
    </section>
  );
}

function AlertRules({ initial, onSaved }: { initial: any; onSaved: () => void }) {
  const [f, setF] = useState({ ...SPOKEN_RULE_DEFAULTS, ...initial });
  const { busy, run } = useAction();
  const num = (k: string) => ({ type: 'number', value: f[k], onChange: (e: { target: { value: string } }) => setF({ ...f, [k]: Number(e.target.value) }) });
  const hours = Array.from({ length: 24 }, (_, h) => h);
  const label = (h: number) => `${h % 12 || 12} ${h < 12 ? 'am' : 'pm'}`;
  const hourField = (k: string, text: string) => (
    <SelectField label={text} value={f[k]} onChange={(e) => setF({ ...f, [k]: Number(e.target.value) })}>
      {hours.map((h) => <option key={h} value={h}>{label(h)}</option>)}
    </SelectField>
  );
  const check = (k: string, text: string) => (
    <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="accent-[var(--brand)]" checked={f[k]} onChange={(e) => setF({ ...f, [k]: e.target.checked })} />{text}</label>
  );
  return (
    <Card className="max-w-3xl space-y-5 p-4">
      <section className="space-y-3">
        <h2 className="text-[15px] font-semibold">Follow-up reminders</h2>
        <div className="grid gap-3 sm:grid-cols-2">
          <TextField label="Remind before due (minutes)" min={0} max={1440} {...num('reminder_minutes')} />
          <TextField label="Repeat overdue alert every (minutes)" min={10} max={1440} {...num('overdue_repeat_minutes')} />
          <TextField label="Overdue alerts per follow-up" min={0} max={10} hint="0 turns overdue alerts off." {...num('overdue_max_alerts')} />
          <TextField label="Tell the manager after (minutes)" min={0} max={10080} hint="0 turns this off." {...num('escalate_after_minutes')} />
        </div>
      </section>
      <section className="space-y-3">
        <h2 className="text-[15px] font-semibold">Morning summary</h2>
        {check('morning_summary', 'Send each person their overdue and due-today count')}
        <div className="max-w-52">{hourField('summary_hour', 'Send at')}</div>
      </section>
      <section className="space-y-3">
        <h2 className="text-[15px] font-semibold">Quiet hours</h2>
        {check('quiet_enabled', 'No phone or WhatsApp alerts during these hours')}
        <p className="text-[13px] text-muted">Alerts still appear in the bell. Overdue alerts wait until quiet hours end.</p>
        <div className="grid max-w-md gap-3 grid-cols-2">{hourField('quiet_start', 'From')}{hourField('quiet_end', 'Until')}</div>
      </section>
      <section className="space-y-2">
        <h2 className="text-[15px] font-semibold">WhatsApp messages to staff</h2>
        <p className="text-[13px] text-muted">These use staff_ templates, which Meta must approve first. Send them for approval under Broadcasts, Templates.</p>
        {check('whatsapp_new_lead', 'New lead assigned')}
        {check('whatsapp_followup', 'Follow-up reminder and morning summary')}
        {check('whatsapp_overdue', 'Overdue follow-up')}
      </section>
      <SpokenRules f={f} setF={setF} />
      <Button variant="primary" busy={busy} onClick={async () => { if (await run(() => api.put('/settings/alerts', f), 'Alert rules saved')) onSaved(); }}>Save</Button>
    </Card>
  );
}

/** Puts everyone's pinned menu pages back to the starting pins for their role. Asks first, and the server writes it to the audit log. */
function ResetPins() {
  const confirm = useConfirm();
  const { busy, run } = useAction();
  const reset = async () => {
    const ok = await confirm({
      title: 'Reset everyone\'s pins?',
      body: 'Every person\'s pinned menu pages go back to the starting pins for their role. Anyone who pinned their own pages loses that choice. Nothing else changes. This is written to the audit log.',
      confirmLabel: 'Reset pins',
      danger: true,
    });
    if (!ok) return;
    const done = await run(() => api.post('/account/pins/reset-all', { confirm: true }), 'Everyone\'s pins were reset');
    if (done) window.dispatchEvent(new Event('pins-changed'));
  };
  return (
    <Card tone="gold">
      <CardHeader tone="gold" icon={<SettingsIcon size={16} />} title="Menu pins" />
      <div className="flex flex-wrap items-center gap-3 border-t border-line px-4 py-3">
        <p className="min-w-0 flex-1 text-[13px] text-muted">Each person can pin up to 8 pages to the top of their menu. Use this to start everyone again from the default pins for their role.</p>
        <Button busy={busy} onClick={() => void reset()}>Reset everyone&apos;s pins to the default</Button>
      </div>
    </Card>
  );
}

/**
 * Company-wide on/off switches, one per row in groups. Who may see and use each one is set on the Permissions screen.
 * Before saving, a summary lists what is being switched off. Nothing is deleted by a switch.
 */
function FeatureSwitches() {
  const { refresh } = useAuth();
  const { data, error, loading, reload } = useApi<{ features: Record<string, boolean>; catalog: FeatureDef[] }>('/features');
  const [f, setF] = useState<Record<string, boolean> | null>(null);
  const [confirming, setConfirming] = useState(false);
  const { busy, run } = useAction();
  useEffect(() => { if (data && !f) setF(data.features); }, [data, f]);
  if (loading || (!f && !error)) return <Spinner />;
  if (error || !f || !data) return <ErrorNote>{error}</ErrorNote>;
  const saved = data.features;
  // The server's list, with the group and dependency from this screen's own copy filled in for any entry that lacks them.
  const catalog = data.catalog.map((c): FeatureDef => {
    const mine = FEATURES.find((x) => x.key === c.key);
    return { ...mine, ...c, group: c.group ?? mine?.group ?? 'Team and admin options', needs: c.needs ?? mine?.needs };
  });
  const label = (key: string) => catalog.find((c) => c.key === key)?.label ?? key;
  /** On only when its own switch is on and what it needs is on too. */
  const live = (values: Record<string, boolean>, c: FeatureDef) => values[c.key] && (!c.needs || values[c.needs]);
  const goingOff = catalog.filter((c) => live(saved, c) && !live(f, c));
  const goingOn = catalog.filter((c) => !live(saved, c) && live(f, c));
  const changed = catalog.some((c) => saved[c.key] !== f[c.key]);
  const save = async () => {
    if (await run(() => api.put('/features', f), 'Features saved')) {
      setConfirming(false);
      setF(null);
      await Promise.all([reload(), refresh()]);
    }
  };
  const names = (list: FeatureDef[]) => list.map((c) => (c.needs && f[c.key] && !f[c.needs] ? `${c.label} (because ${label(c.needs)} is off)` : c.label)).join(', ');
  return (
    <div className="max-w-3xl space-y-3">
      <Suspense fallback={null}><SharedSettings /></Suspense>
      <p className="text-sm text-muted">Switch parts of the CRM on or off for the whole company. A part that is off is hidden from the menu and the dashboard, and the server refuses it too. No data is deleted: switching it back on brings everything back. Who can use a part that is on is still set in Team → Permissions.</p>
      {FEATURE_GROUPS.map((group) => {
        const rows = catalog.filter((c) => c.group === group);
        if (!rows.length) return null;
        return (
          <Card key={group} tone="brand">
            <CardHeader title={group} />
            <ul className="divide-y divide-line border-t border-line">
              {rows.map((c) => {
                const waiting = Boolean(c.needs && !f[c.needs]);
                const dependants = catalog.filter((d) => d.needs === c.key);
                return (
                  <li key={c.key} className={cx('flex items-start gap-3 px-4 py-3', waiting && 'opacity-60')}>
                    <span className="min-w-0 flex-1">
                      <span className="block text-sm font-medium text-ink">{c.label}</span>
                      <span className="block text-[13px] text-muted">{c.hint}</span>
                      {waiting && <span className="mt-1 block text-[13px] font-medium text-warn-ink">Unavailable while {label(c.needs!)} is off. Your choice here is kept for when it comes back on.</span>}
                      {!waiting && dependants.length > 0 && <span className="mt-1 block text-[13px] text-muted">Switching this off also hides {dependants.map((d) => d.label).join(', ')}.</span>}
                    </span>
                    <span className="flex shrink-0 items-center gap-2 pt-0.5">
                      <span className="w-7 text-right text-xs font-medium text-muted">{live(f, c) ? 'On' : 'Off'}</span>
                      <Switch checked={Boolean(f[c.key])} disabled={waiting} label={`${c.label}: ${f[c.key] ? 'on' : 'off'}`} onChange={(next) => setF({ ...f, [c.key]: next })} />
                    </span>
                  </li>
                );
              })}
            </ul>
          </Card>
        );
      })}
      <div className="flex flex-wrap items-center gap-2">
        <Button variant="primary" busy={busy} disabled={!changed} onClick={() => setConfirming(true)}>Save</Button>
        {changed && <Button variant="ghost" onClick={() => setF(saved)}>Undo changes</Button>}
        {!changed && <span className="text-[13px] text-muted">No changes yet.</span>}
      </div>
      <ResetPins />
      {confirming && (
        <Modal title="Save feature switches?" onClose={() => setConfirming(false)}>
          <div className="space-y-2 text-sm">
            {goingOff.length > 0 && <p className="text-ink"><b>You are switching off:</b> {names(goingOff)}.</p>}
            {goingOn.length > 0 && <p className="text-ink"><b>You are switching on:</b> {names(goingOn)}.</p>}
            {!goingOff.length && !goingOn.length && <p className="text-ink">Your choices are saved. Nothing changes for anyone yet.</p>}
            {goingOff.length > 0 && <p className="text-muted">These parts are hidden for everyone and the server refuses them. Their data is kept, and switching them back on brings everything back.</p>}
          </div>
          <div className="mt-4 flex justify-end gap-2">
            <Button onClick={() => setConfirming(false)}>Go back</Button>
            <Button variant="primary" busy={busy} onClick={save}>Save</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

/** The Android app file staff download from /app, and the iPhone link. Administrators only. */
function MobileAppSettings() {
  const { data, error, loading, reload } = useApi('/mobile-app');
  const [version, setVersion] = useState('');
  const [notes, setNotes] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [percent, setPercent] = useState<number | null>(null);
  const [ios, setIos] = useState<string | null>(null);
  const [removing, setRemoving] = useState(false);
  const { busy, run } = useAction();
  if (loading) return <Spinner />;
  if (error || !data) return <ErrorNote>{error}</ErrorNote>;
  const mb = (n: number) => `${(n / 1048576).toFixed(1)} MB`;
  const apk = data.apk;
  const upload = async () => {
    if (!file) return;
    if (!file.name.toLowerCase().endsWith('.apk')) return run(async () => { throw new Error('Choose the .apk file.'); });
    if (file.size > data.max_size) return run(async () => { throw new Error(`The file is ${mb(file.size)}. The limit is ${mb(data.max_size)}.`); });
    setPercent(0);
    const done = await run(() => uploadWithProgress(`/mobile-app/apk?version=${encodeURIComponent(version)}&notes=${encodeURIComponent(notes)}`, file, setPercent), 'App uploaded');
    setPercent(null);
    if (done) { setFile(null); setVersion(''); setNotes(''); void reload(); }
  };
  return (
    <div className="max-w-2xl space-y-3">
      <Card tone="ok" className="p-4">
        <CardHeader tone="ok" icon={<Smartphone size={16} />} title="Android app" hint="Staff download it from the link below or by scanning the QR code. Uploading a new version replaces the old one; no redeploy is needed." />
        {apk ? (
          <div className="mt-2 flex flex-wrap items-center gap-3 rounded-lg bg-surface-2 px-3 py-2.5">
            <div className="min-w-0 flex-1 text-sm">
              <p className="font-medium text-ink">Version {apk.version} · {mb(apk.size)}</p>
              <p className="text-[13px] text-muted">Uploaded {dateTime(apk.uploaded_at)} by {apk.uploaded_by}{apk.notes ? ` · ${apk.notes}` : ''}</p>
            </div>
            <a href="/app/download"><Button size="sm">Download</Button></a>
            <Button size="sm" variant="ghost" onClick={() => setRemoving(true)}><Trash2 size={14} />Remove</Button>
          </div>
        ) : <Notice>No Android app uploaded yet. The download page says it is coming soon, and the sign-in page shows no button.</Notice>}

        <div className="mt-4 grid gap-3 sm:grid-cols-2">
          <TextField label="Version" required placeholder="e.g. 1.2.0" maxLength={20} value={version} onChange={(e) => setVersion(e.target.value)} />
          <TextField label="What's new (optional)" maxLength={300} placeholder="e.g. Faster calling screen" value={notes} onChange={(e) => setNotes(e.target.value)} />
        </div>
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <label className="inline-flex cursor-pointer items-center gap-2 rounded-lg border border-line px-3 py-2 text-sm hover:bg-surface-2">
            <input type="file" accept=".apk,application/vnd.android.package-archive" className="sr-only" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
            {file ? `${file.name} · ${mb(file.size)}` : 'Choose the .apk file'}
          </label>
          <Button variant="primary" busy={busy} disabled={!file || !version.trim()} onClick={upload}>{apk ? 'Upload new version' : 'Upload app'}</Button>
        </div>
        {percent !== null && (
          <div className="mt-3" role="progressbar" aria-valuenow={percent} aria-valuemin={0} aria-valuemax={100} aria-label="Upload progress">
            <div className="h-2 overflow-hidden rounded-full bg-surface-2"><div className="h-full bg-brand transition-[width]" style={{ width: `${percent}%` }} /></div>
            <p className="mt-1 text-[13px] text-muted">{percent < 100 ? `Uploading… ${percent}%` : 'Checking the file…'}</p>
          </div>
        )}
      </Card>

      <Card tone="info" className="p-4">
        <CardHeader tone="info" icon={<Cloud size={16} />} title="Download page" hint="Share this link on WhatsApp, or show the QR code at the office." />
        <div className="mt-2 flex flex-wrap items-center gap-4">
          <img src="/app/qr.svg" alt="QR code for the download page" className="size-32 rounded-lg border border-line bg-white p-1" />
          <div className="min-w-0 space-y-2">
            <code className="block break-all text-sm text-ink">{data.download_page}</code>
            <div className="flex gap-2">
              <Button size="sm" onClick={() => run(async () => { await navigator.clipboard.writeText(data.download_page); }, 'Link copied')}><Copy size={14} />Copy link</Button>
              <a href="/app" target="_blank" rel="noreferrer"><Button size="sm" variant="ghost">Open page</Button></a>
            </div>
          </div>
        </div>
      </Card>

      <Card tone="violet" className="p-4">
        <CardHeader tone="violet" icon={<Smartphone size={16} />} title="iPhone app" hint="When the iPhone app is ready on TestFlight or the App Store, paste its link here. Until then, iPhone users are shown how to add the CRM to their home screen." />
        <div className="mt-2 flex gap-2">
          <Input aria-label="iPhone app link" placeholder="https://testflight.apple.com/join/…" value={ios ?? data.links.ios_url} onChange={(e) => setIos(e.target.value)} />
          <Button busy={busy} onClick={() => run(async () => { await api.put('/mobile-app/links', { ios_url: (ios ?? data.links.ios_url).trim() }); setIos(null); await reload(); }, 'Saved')}>Save</Button>
        </div>
      </Card>

      {removing && (
        <Modal title="Remove the Android app?" onClose={() => setRemoving(false)}>
          <p className="text-sm text-ink">Staff will no longer be able to download it. Phones that already have it keep working.</p>
          <div className="mt-3 flex justify-end gap-2">
            <Button onClick={() => setRemoving(false)}>Cancel</Button>
            <Button variant="primary" busy={busy} onClick={() => run(async () => { await api.del('/mobile-app/apk'); setRemoving(false); await reload(); }, 'App removed')}>Remove</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function LabelSettings() {
  const { data } = useApi('/directory');
  const [rows, setRows] = useState<{ name: string; color: string }[] | null>(null);
  const { busy, run } = useAction();
  useEffect(() => { if (data && !rows) setRows(data.labels); }, [data, rows]);
  if (!rows) return <Spinner />;
  const update = (i: number, patch: object) => setRows(rows.map((r, n) => (n === i ? { ...r, ...patch } : r)));
  return (
    <Card className="max-w-xl p-4">
      <p className="mb-3 text-sm text-muted">Staff pick from these labels on leads and WhatsApp chats. Renaming one does not change leads already tagged.</p>
      <div className="space-y-2">
        {rows.map((r, i) => (
          <div key={i} className="grid grid-cols-[1fr_7rem_auto_auto] items-center gap-2">
            <Input aria-label="Label name" maxLength={30} value={r.name} onChange={(e) => update(i, { name: e.target.value })} />
            <select aria-label="Label colour" className="h-10 rounded-lg border border-line bg-surface px-2 text-sm text-ink capitalize" value={r.color} onChange={(e) => update(i, { color: e.target.value })}>
              {Object.keys(LABEL_COLORS).map((c) => <option key={c}>{c}</option>)}
            </select>
            <LabelChip name={r.name || 'Label'} catalog={[{ name: r.name || 'Label', color: r.color }]} />
            <IconButton label="Remove label" onClick={() => setRows(rows.filter((_, n) => n !== i))}><Trash2 size={16} /></IconButton>
          </div>
        ))}
      </div>
      <div className="mt-3 flex gap-2">
        <Button onClick={() => setRows([...rows, { name: '', color: 'teal' }])}><Plus size={15} />Add label</Button>
        <Button variant="primary" busy={busy} onClick={() => run(() => api.put('/labels', { labels: rows.filter((r) => r.name.trim()) }), 'Labels saved')}>Save</Button>
      </div>
    </Card>
  );
}

function Rules({ initial }: { initial: any }) {
  const { on } = useAuth();
  const [f, setF] = useState(initial);
  const { busy, run } = useAction();
  useEffect(() => setF(initial), [initial]);
  const num = (k: string) => ({ value: f[k], type: 'number', onChange: (e: any) => setF({ ...f, [k]: Number(e.target.value) }) });
  return (
    <Card className="max-w-2xl p-4">
      <div className="grid gap-3 sm:grid-cols-2">
        <TextField label="First response alert (minutes)" hint="Alerts the assigned person and managers." {...num('sla_minutes')} />
        <TextField label="Unit hold time (hours)" hint="Holds release automatically." {...num('hold_hours')} />
        {/* Discount approvals switched off: the limit is hidden and kept as it is. */}
        {on('discounts') && <TextField label="Site head discount limit (%)" hint="Above this needs admin approval." {...num('discount_limit_percent')} />}
        <div className="grid grid-cols-2 gap-3">
          <TextField label="Office opens (hour)" type="number" min="0" max="23" value={f.business_hours.start} onChange={(e) => setF({ ...f, business_hours: { ...f.business_hours, start: Number(e.target.value) } })} />
          <TextField label="Office closes (hour)" type="number" min="1" max="24" value={f.business_hours.end} onChange={(e) => setF({ ...f, business_hours: { ...f.business_hours, end: Number(e.target.value) } })} />
        </div>
      </div>
      <fieldset className="mt-4">
        <legend className="text-[13px] font-medium">Hide customer phone numbers from</legend>
        <div className="mt-1 flex flex-wrap gap-x-4 gap-y-1">
          {ROLES.filter((r) => r !== 'admin').map((r) => (
            <label key={r} className="flex items-center gap-2 text-sm">
              <input type="checkbox" className="accent-[var(--brand)]" checked={f.mask_phone_roles.includes(r)}
                onChange={(e) => setF({ ...f, mask_phone_roles: e.target.checked ? [...f.mask_phone_roles, r] : f.mask_phone_roles.filter((x: string) => x !== r) })} />
              {ROLE_LABELS[r]}
            </label>
          ))}
        </div>
      </fieldset>
      <div className="mt-4 grid gap-3 sm:grid-cols-2">
        <SelectField label="Lead assignment" value={f.routing_mode} onChange={(e) => setF({ ...f, routing_mode: e.target.value })}>
          <option value="round_robin">Round robin</option><option value="workload">Fewest open leads</option>
        </SelectField>
        <TextField label="Quiet lead alert (days)" hint="0 turns it off." {...num('inactive_alert_days')} />
        <TextField label="Auto-reassign after (days)" hint="0 turns it off." {...num('auto_reassign_days')} />
        <TextField label="Follow-up nudge after (days)" {...num('drip_wait_days')} />
        <TextField label="Daily WhatsApp broadcast limit" hint="Keep within your Meta messaging tier." {...num('wa_daily_limit')} />
        <TextField label="Cost per marketing message (₹)" hint="Enter your current Meta rate for estimates." type="number" step="0.01" value={f.wa_cost_per_message ?? ''} onChange={(e) => setF({ ...f, wa_cost_per_message: e.target.value === '' ? null : Number(e.target.value) })} />
      </div>
      <div className="mt-3"><TextField label="Extra pipeline stages" hint="Separate with commas." value={f.custom_stages.join(', ')} onChange={(e) => setF({ ...f, custom_stages: e.target.value.split(',').map((s: string) => s.trimStart()) })} /></div>
      <label className="mt-4 flex items-start gap-2 text-sm">
        <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={f.enforce_call_updates} onChange={(e) => setF({ ...f, enforce_call_updates: e.target.checked })} />
        <span>Require a call result before the next lead<span className="block text-xs text-muted">Staff must save each outcome in Calling.</span></span>
      </label>
      <label className="mt-2 flex items-start gap-2 text-sm">
        <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={f.record_calls} onChange={(e) => setF({ ...f, record_calls: e.target.checked })} />
        <span>Record office line calls<span className="block text-xs text-muted">Customers must be told that calls are recorded, for example by a message at the start of the call.</span></span>
      </label>
      <div className="mt-3 max-w-xs"><TextField label="Keep call recordings for (days)" hint="0 keeps them for ever. Older recordings are deleted each night." type="number" min="0" value={f.recording_retention_days ?? 0} onChange={(e) => setF({ ...f, recording_retention_days: Number(e.target.value) })} /></div>
      <fieldset className="mt-4">
        <legend className="text-[13px] font-medium">Default payment plan</legend>
        <p className="mb-2 text-xs text-muted">Pre-fills new booking schedules. Percentages should add up to 100.</p>
        <div className="space-y-2">
          {f.payment_plan.map((row: { label: string; percent: number }, i: number) => {
            const update = (patch: object) => setF({ ...f, payment_plan: f.payment_plan.map((x: object, n: number) => (n === i ? { ...x, ...patch } : x)) });
            return (
              <div key={i} className="grid grid-cols-[1fr_5.5rem_auto] gap-2">
                <Input aria-label="Milestone" placeholder="Milestone" value={row.label} onChange={(e) => update({ label: e.target.value })} />
                <Input aria-label="Percent" type="number" value={row.percent} onChange={(e) => update({ percent: Number(e.target.value) })} />
                <IconButton label="Remove milestone" onClick={() => setF({ ...f, payment_plan: f.payment_plan.filter((_: object, n: number) => n !== i) })}><Trash2 size={16} /></IconButton>
              </div>
            );
          })}
        </div>
        <Button size="sm" className="mt-2" onClick={() => setF({ ...f, payment_plan: [...f.payment_plan, { label: '', percent: 10 }] })}><Plus size={15} />Add milestone</Button>
      </fieldset>
      <Button className="mt-4" variant="primary" busy={busy} onClick={() => run(() => api.put('/settings', { ...f, custom_stages: f.custom_stages.map((s: string) => s.trim()).filter(Boolean) }), 'Settings saved')}>Save</Button>
    </Card>
  );
}

/** Admin: how many points each fact is worth, and where Hot and Warm start. Saving works every lead's score out again. */
function ScoringCard() {
  const { data, reload } = useApi('/scoring');
  const [f, setF] = useState<any>(null);
  const [saved, setSaved] = useState('');
  const { busy, run } = useAction();
  useEffect(() => { if (data) setF(data.rules); }, [data]);
  if (!data || !f) return null;
  const n = (v: string) => Math.max(0, Math.round(Number(v) || 0));
  const save = async () => {
    const r = await run(() => api.put('/scoring', f));
    if (r) { setSaved(`Saved. ${r.rescoring} lead scores are being worked out again in the background; each change shows in the lead's score history.`); void reload(); }
  };
  return (
    <Card className="mt-4 max-w-2xl">
      <CardHeader tone="gold" icon={<Sparkles size={16} />} title="Lead scoring" hint="Points for each fact about a lead. The score decides Hot, Warm and Cold unless a person sets it. AI only suggests." />
      <div className="space-y-4 px-4 pb-4">
        <div className="grid gap-2 sm:grid-cols-2">
          {data.factors.map((x: any) => (
            <label key={x.key} className="flex items-center justify-between gap-2 text-sm">
              <span className="min-w-0"><span className="block truncate text-ink">{x.label}</span><span className="text-xs text-muted">{x.source}</span></span>
              <Input aria-label={`Points for ${x.label}`} type="number" min="0" max="100" className="w-20 text-right" value={f.weights[x.key]}
                onChange={(e) => setF({ ...f, weights: { ...f.weights, [x.key]: n(e.target.value) } })} />
            </label>
          ))}
        </div>
        <div className="grid gap-3 sm:grid-cols-4">
          <TextField label="Hot from" type="number" min="2" max="100" value={f.hot} onChange={(e) => setF({ ...f, hot: n(e.target.value) })} />
          <TextField label="Warm from" type="number" min="1" max="99" value={f.warm} onChange={(e) => setF({ ...f, warm: n(e.target.value) })} />
          <TextField label="WhatsApp replies, most" type="number" min="0" max="100" value={f.replies_max} onChange={(e) => setF({ ...f, replies_max: n(e.target.value) })} />
          <TextField label="Lost or unqualified, at most" type="number" min="0" max="100" value={f.low_stage_cap} onChange={(e) => setF({ ...f, low_stage_cap: n(e.target.value) })} />
        </div>
        {f.warm >= f.hot && <p className="text-sm text-danger-ink">Warm must start below Hot.</p>}
        {saved && <p className="text-sm text-ok-ink">{saved}</p>}
        <div className="flex flex-wrap gap-2">
          <Button variant="primary" busy={busy} disabled={f.warm >= f.hot} onClick={save}>Save and rescore</Button>
          <Button onClick={() => setF({ ...data.defaults })}>Back to the defaults</Button>
        </div>
      </div>
    </Card>
  );
}

function ReportSchedule({ settings, runs, onSaved }: { settings: any; runs: any[]; onSaved: () => void }) {
  const [s, setS] = useState(settings.report_schedule);
  const { busy, run } = useAction();
  const flag = (k: string, label: string) => (
    <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="accent-[var(--brand)]" checked={s[k]} onChange={(e) => setS({ ...s, [k]: e.target.checked })} />{label}</label>
  );
  const save = () => run(() => api.put('/settings', { ...settings, report_schedule: s }), 'Schedule saved');
  const toast = useToast();
  // Say honestly when the email or WhatsApp copy did not go: the report itself is always in the notifications.
  const sendNow = async () => {
    const out = await run(() => api.post<{ ok: boolean; runs?: { channel: string; status: string }[] }>('/reports/send-now', { period: 'daily' }));
    if (out) {
      // 'simulated' (WhatsApp not connected, e.g. a demo install) is a normal outcome, not a failure.
      const failed = (out.runs ?? []).filter((r) => r.channel !== 'app' && r.status !== 'sent' && r.status !== 'simulated');
      toast(failed.length
        ? `Report is in your notifications, but ${failed.map((r) => `${r.channel === 'email' ? 'email' : 'WhatsApp'}: ${r.status}`).join('; ')}`
        : 'Report sent to you', failed.length > 0);
    }
    onSaved();
  };
  return (
    <div className="max-w-2xl space-y-4">
      <Card className="p-4">
        <p className="mb-3 text-sm text-muted">Goes to admins, sales managers and site heads, each limited to what they may see.</p>
        <div className="space-y-1.5">{flag('daily', 'Send a daily report')}{flag('weekly', 'Send a weekly report on Mondays')}{flag('email', 'By email, with Excel and PDF attached')}{flag('whatsapp', 'By WhatsApp to their mobile number')}</div>
        <div className="mt-3 w-40"><TextField label="Send at (hour, IST)" type="number" min="0" max="23" value={s.hour} onChange={(e) => setS({ ...s, hour: Number(e.target.value) })} /></div>
        <div className="mt-3 flex gap-2"><Button variant="primary" busy={busy} onClick={save}>Save</Button><Button busy={busy} onClick={sendNow}>Send me one now</Button></div>
      </Card>
      {!!runs.length && (
        <Card>
          <CardHeader title="Recent reports" />
          <ul className="divide-y divide-line">{runs.map((r) => (
            <li key={r.id} className="flex justify-between gap-3 px-4 py-2 text-sm"><span>{r.user_name}, {r.period}, {r.channel}</span><span className="text-muted">{r.status} · {dateTime(r.created_at)}</span></li>
          ))}</ul>
        </Card>
      )}
    </div>
  );
}

/** Settings, Security: two-factor for admins, screenshot protection and everyone's sign-in history. Admins only. */
function SecuritySettings() {
  const { user } = useAuth();
  if (user?.role !== 'admin') return <Card className="max-w-3xl p-4 text-sm text-muted">Only an admin can change security settings.</Card>;
  return (
    <div className="space-y-3">
      <AdminTwoFactorCard />
      <ScreenProtectionCard />
      <CaptureHistory />
      <LoginHistory />
    </div>
  );
}

/** Two switches: block screenshots in the Android apps, and the watermark on the website. Every change goes to the audit log. */
function ScreenProtectionCard() {
  const { refresh } = useAuth();
  const { data, reload } = useApi('/security/screen');
  const { busy, run } = useAction();
  if (!data) return <Spinner />;
  const save = async (next: { block: boolean; watermark: boolean; alerts: boolean }, message: string) => {
    if (await run(() => api.put('/security/screen', next), message)) { void reload(); void refresh(); }
  };
  return (
    <Card tone={data.block && data.watermark ? 'ok' : 'warn'} className="max-w-3xl">
      <CardHeader tone={data.block && data.watermark ? 'ok' : 'warn'} icon={<ShieldCheck size={16} />} title="Screenshot protection"
        hint="Stops customer details leaving the CRM as screenshots." />
      <div className="divide-y divide-line px-4 pb-2">
        <div className="flex items-center justify-between gap-3 py-3">
          <div>
            <p className="text-sm font-medium text-ink">Block screenshots in the Android apps</p>
            <p className="text-[13px] text-muted">The CRM app and the Call Sync app: screenshots and screen recordings come out black, and the app is hidden in the recent-apps view.</p>
          </div>
          <Switch label="Block screenshots in the Android apps" checked={data.block} busy={busy}
            onChange={(block) => save({ ...data, block }, block ? 'Screenshots are blocked in the apps' : 'Screenshots are allowed in the apps')} />
        </div>
        <div className="flex items-center justify-between gap-3 py-3">
          <div>
            <p className="text-sm font-medium text-ink">Watermark on the website</p>
            <p className="text-[13px] text-muted">A faint line with the person's name, phone and the time across every page. A browser cannot stop screenshots, but any leaked one shows who took it.</p>
          </div>
          <Switch label="Watermark on the website" checked={data.watermark} busy={busy}
            onChange={(watermark) => save({ ...data, watermark }, watermark ? 'Watermark is on' : 'Watermark is off')} />
        </div>
        <div className="flex items-center justify-between gap-3 py-3">
          <div>
            <p className="text-sm font-medium text-ink">Alert admins about screenshot attempts</p>
            <p className="text-[13px] text-muted">The Android apps report who took a screenshot (Android 14 and newer) or started a screen recording (Android 15 and newer), on which phone and screen. Every admin gets a notification. Older phones and browsers cannot report this.</p>
          </div>
          <Switch label="Alert admins about screenshot attempts" checked={data.alerts} busy={busy}
            onChange={(alerts) => save({ ...data, alerts }, alerts ? 'Screenshot alerts are on' : 'Screenshot alerts are off')} />
        </div>
        <p className="py-2 text-[13px] text-muted">Nothing can stop someone photographing a screen with another phone. Every change here is recorded in the Audit log.</p>
      </div>
    </Card>
  );
}

/** Screenshots and screen recordings the Android apps reported: who, when, which phone and screen. */
function CaptureHistory() {
  const { data } = useApi('/security/captures');
  return (
    <Card className="max-w-5xl">
      <CardHeader icon={<ShieldCheck size={16} />} title="Screenshot attempts" hint="Reported by the Android apps on Android 14 and newer (screenshots) and Android 15 and newer (screen recordings)." />
      <div className="px-4 pb-4">
        {!data ? <Spinner /> : !data.rows.length ? <Empty title="No screenshot attempts reported" art="files" /> : (
          <div className="overflow-x-auto">
            <table className="w-full text-[13px]">
              <thead className="text-left text-muted"><tr><th className="py-1.5 pr-3">When</th><th className="pr-3">Person</th><th className="pr-3">What</th><th className="pr-3">App</th><th className="pr-3">Phone</th><th>Screen</th></tr></thead>
              <tbody className="divide-y divide-line">{data.rows.map((r: any) => (
                <tr key={r.id}>
                  <td className="whitespace-nowrap py-1.5 pr-3">{dateTime(r.at)}</td>
                  <td className="pr-3 font-medium text-ink">{r.name || 'Unknown'}</td>
                  <td className="pr-3 text-danger-ink">{r.kind === 'screenshot' ? 'Screenshot' : 'Screen recording'}</td>
                  <td className="pr-3">{r.where}</td>
                  <td className="pr-3">{r.device || '—'}</td>
                  <td>{r.screen || '—'}</td>
                </tr>
              ))}</tbody>
            </table>
          </div>
        )}
      </div>
    </Card>
  );
}

const LOGIN_KINDS = [{ value: '', label: 'All results' }, { value: 'open', label: 'Opened the CRM' }, { value: 'success', label: 'Signed in' }, { value: 'failed', label: 'Failed' }, { value: 'signout', label: 'Signed out' }];

/** Every person's sign-ins: who, when, result, where from, device and network address. Passwords are never stored or shown. */
function LoginHistory() {
  const [person, setPerson] = useState('');
  const [kind, setKind] = useState('');
  const query = new URLSearchParams(Object.entries({ user: person, kind }).filter(([, v]) => v)).toString();
  const { data } = useApi(`/security/logins${query ? `?${query}` : ''}`);
  return (
    <Card className="max-w-5xl">
      <CardHeader icon={<ShieldCheck size={16} />} title="Login history" hint="Every sign-in to the CRM, the Android app and the Call Sync app. Passwords are never stored or shown." />
      <div className="space-y-3 px-4 pb-4">
        {!data ? <Spinner /> : (
          <>
            <div className="overflow-x-auto">
              <table className="w-full text-[13px]">
                <thead className="text-left text-muted"><tr><th className="py-1.5 pr-3">Person</th><th className="pr-3">Last active</th><th className="pr-3">Last sign-in</th><th className="pr-3">Sign-ins (30 days)</th><th>Failed (30 days)</th></tr></thead>
                <tbody className="divide-y divide-line">{data.people.map((p: any) => (
                  <tr key={p.id} className={p.status === 'active' ? '' : 'text-muted'}>
                    <td className="py-1.5 pr-3"><button className="text-left font-medium text-ink hover:underline" onClick={() => setPerson(String(p.id))}>{p.name}</button>{p.status !== 'active' && ' (inactive)'}</td>
                    <td className="pr-3">{p.last_active ? dateTime(p.last_active) : 'Never'}</td>
                    <td className="pr-3">{p.last_login ? dateTime(p.last_login) : 'Never'}</td>
                    <td className="pr-3 num">{p.logins_30d}</td>
                    <td className={cx('num', p.failed_30d >= 5 && 'font-semibold text-danger-ink')}>{p.failed_30d}{p.failed_30d >= 5 && ' — check this'}</td>
                  </tr>
                ))}</tbody>
              </table>
            </div>
            <div className="flex flex-wrap items-end gap-2 pt-2">
              <SelectField label="Person" value={person} onChange={(e) => setPerson(e.target.value)}>
                <option value="">Everyone</option>
                {data.people.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
              </SelectField>
              <SelectField label="Result" value={kind} onChange={(e) => setKind(e.target.value)}>
                {LOGIN_KINDS.map((k) => <option key={k.value} value={k.value}>{k.label}</option>)}
              </SelectField>
              <span className="pb-2 text-[13px] text-muted">{data.rows.length === 500 ? 'Newest 500 shown' : `${data.rows.length} shown`}</span>
            </div>
            <div className="overflow-x-auto">
              <table className="w-full text-[13px]">
                <thead className="text-left text-muted"><tr><th className="py-1.5 pr-3">When</th><th className="pr-3">Person</th><th className="pr-3">Result</th><th className="pr-3">Where</th><th className="pr-3">Device</th><th>Network address</th></tr></thead>
                <tbody className="divide-y divide-line">{data.rows.map((r: any) => (
                  <tr key={r.id}>
                    <td className="whitespace-nowrap py-1.5 pr-3">{dateTime(r.at)}</td>
                    <td className="pr-3">{r.name || (r.typed_email ? `Unknown (${r.typed_email})` : 'Unknown')}</td>
                    <td className={cx('pr-3', r.kind === 'failed' && 'text-danger-ink', r.kind === 'success' && 'text-ok-ink')}>{r.result}</td>
                    <td className="pr-3">{r.where}</td>
                    <td className="pr-3">{r.device || '—'}</td>
                    <td className="num">{r.ip || '—'}</td>
                  </tr>
                ))}</tbody>
              </table>
              {!data.rows.length && <Empty title="No sign-ins match" art="files" />}
            </div>
          </>
        )}
      </div>
    </Card>
  );
}

/** Whether admin accounts must use two-factor login. Only an admin sees or changes it, after re-entering their password. */
function AdminTwoFactorCard() {
  const { user, refresh } = useAuth();
  const { data, reload } = useApi(user?.role === 'admin' ? '/security/admin-2fa' : null);
  const [want, setWant] = useState<boolean | null>(null);
  const [f, setF] = useState({ password: '', code: '' });
  const [alsoMine, setAlsoMine] = useState(true);
  const { busy, run } = useAction();
  if (user?.role !== 'admin') return <Card className="max-w-3xl p-4 text-sm text-muted">Only an admin can change security settings.</Card>;
  if (!data) return <Spinner />;
  const turningOff = want === false;
  const save = async () => {
    const mine = !want && user.two_factor && alsoMine;
    const r = await run(() => api.put('/security/admin-2fa', { required: want, password: f.password, code: f.code || undefined, also_mine: mine }),
      want ? 'Admins must use two-factor login again' : mine ? 'Two-factor login is optional, and off for your account' : 'Two-factor login is now optional for admins');
    if (r) { setWant(null); setF({ password: '', code: '' }); void reload(); void refresh(); }
  };
  return (
    <Card tone={data.required ? 'ok' : 'warn'} className="max-w-3xl">
      <CardHeader tone={data.required ? 'ok' : 'warn'} icon={<ShieldCheck size={16} />} title="Two-factor login for admins"
        hint={data.required ? 'On: every admin must use a code from their phone to sign in.' : 'Off: each admin chooses on their own Account page.'}
        action={<Switch label="Require two-factor login for admins" checked={want ?? data.required} onChange={(next) => setWant(next === data.required ? null : next)} />} />
      <div className="space-y-3 px-4 pb-4">
        {data.demo && <p className="text-[13px] text-muted">This is the demo copy, where the rule is never enforced. It applies on the live site.</p>}
        {want !== null && (
          <>
            {turningOff
              ? <Notice>Admin accounts will be protected by a password only. If an admin's password leaks, someone could take over the whole CRM. Turn this off only if you must.</Notice>
              : <p className="text-[13px] text-muted">Admins without two-factor login will be asked to set it up before they can work.</p>}
            <div className="grid gap-3 sm:grid-cols-2">
              <TextField label="Your login password" type="password" autoComplete="current-password" value={f.password} onChange={(e) => setF({ ...f, password: e.target.value })} />
              {user.two_factor && <TextField label="Code from your authenticator app" inputMode="numeric" autoComplete="one-time-code" value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} />}
            </div>
            {turningOff && user.two_factor && (
              <label className="flex items-center gap-2 text-sm">
                <input type="checkbox" checked={alsoMine} onChange={(e) => setAlsoMine(e.target.checked)} />
                Also turn off two-factor login on my own account, so I'm not asked for a code when I sign in
              </label>
            )}
            <div className="flex flex-wrap gap-2">
              <Button variant="primary" busy={busy} disabled={!f.password || (user.two_factor && !f.code)} onClick={save}>{turningOff ? 'Yes, make it optional' : 'Turn the rule back on'}</Button>
              <Button onClick={() => { setWant(null); setF({ password: '', code: '' }); }}>Cancel</Button>
            </div>
          </>
        )}
        <p className="text-[13px] text-muted">Every change is recorded in the Audit log.</p>
      </div>
    </Card>
  );
}

function DeletedLeads() {
  const { data, reload } = useApi('/leads-deleted');
  const { run } = useAction();
  const { f, set, clear, activeCount } = useFilters(['q', 'date', 'from', 'to'] as const, { prefix: 'del_' });
  if (!data) return <Spinner />;
  const rows = filterRows<any>(data.leads, f, { search: (l) => [l.name, l.stage], date: (l) => l.deleted_at });
  return (
    <>
    <FilterBar search={<SearchBox placeholder="Search deleted leads" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={clear} shown={rows.length} total={data.leads.length} noun="leads">
      <DatePill label="Deleted" preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
    </FilterBar>
    <Card className="max-w-3xl">
      {!rows.length && <Empty title="No deleted leads" art="files" />}
      <ul className="divide-y divide-line">{rows.map((l: any) => (
        <li key={l.id} className="flex items-center justify-between gap-3 px-4 py-2.5 text-sm">
          <span><span className="font-medium text-ink">{l.name}</span><span className="block text-xs text-muted">{l.stage} · deleted {dateTime(l.deleted_at)}</span></span>
          <Button size="sm" onClick={async () => { await run(() => api.post(`/leads/${l.id}/restore`), 'Lead restored'); void reload(); }}>Restore</Button>
        </li>
      ))}</ul>
    </Card>
    </>
  );
}

function BackupCard({ last, reload }: { last: string; reload: () => void }) {
  const [f, setF] = useState({ password: '', passphrase: '', repeat: '' });
  const { busy, run } = useAction();
  const problem = !f.password ? 'Enter your login password.'
    : f.passphrase.length < 12 ? `Your passphrase needs ${12 - f.passphrase.length} more characters.`
    : f.passphrase !== f.repeat ? 'The two passphrases do not match yet.' : '';
  const download = () => run(async () => {
    const res = await fetch('/api/settings/backup', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ password: f.password, passphrase: f.passphrase }) });
    if (!res.ok) throw new Error((await res.json().catch(() => ({}))).error ?? 'The backup failed. Please try again.');
    const link = document.createElement('a');
    link.href = URL.createObjectURL(await res.blob());
    link.download = /filename="(.+)"/.exec(res.headers.get('Content-Disposition') ?? '')?.[1] ?? 'archstone-connect.archstonebackup';
    document.body.append(link);
    link.click();
    link.remove();
    // Removing the file too soon can cancel the download, so it stays available for a while.
    setTimeout(() => URL.revokeObjectURL(link.href), 120000);
    setF({ password: '', passphrase: '', repeat: '' });
    reload();
  }, 'Backup sent to your browser. Check your Downloads folder for the file.');
  return (
    <Card tone="ok" className="max-w-3xl">
      <CardHeader tone="ok" icon={<ShieldCheck size={16} />} title="Offsite backup" hint={last ? `Last downloaded ${dateTime(last)}.` : 'You have not downloaded a backup yet.'} />
      <div className="space-y-3 px-4 pb-4">
        <p className="text-[13px] text-muted">Downloads one encrypted file with your database, uploads and encryption key. Keep it away from this system, for example on a drive or in your own cloud storage. Use Chrome or Edge on a computer. Downloads may not save in the Android app or in other built-in browsers.</p>
        <Notice>Write your passphrase down somewhere safe. It is never stored, so without it this backup cannot be opened by anyone.</Notice>
        <div className="grid gap-3 sm:grid-cols-3">
          <TextField label="Your login password" type="password" autoComplete="current-password" value={f.password} onChange={(e) => setF({ ...f, password: e.target.value })} />
          <TextField label="Backup passphrase" type="password" autoComplete="new-password" hint="At least 12 characters." value={f.passphrase} onChange={(e) => setF({ ...f, passphrase: e.target.value })} />
          <TextField label="Repeat passphrase" type="password" autoComplete="new-password" value={f.repeat} onChange={(e) => setF({ ...f, repeat: e.target.value })} />
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <Button variant="primary" busy={busy} disabled={Boolean(problem)} onClick={download}>Download encrypted backup</Button>
          {problem && <p className="text-[13px] text-muted">{problem}</p>}
        </div>
      </div>
    </Card>
  );
}

function FirebaseCard({ firebase, reload }: { firebase: any; reload: () => void }) {
  const { busy, run } = useAction();

  const readJson = async (file: File, what: string) => {
    try {
      return JSON.parse(await file.text());
    } catch {
      throw new Error(`That is not a ${what} file.`);
    }
  };
  const upload = (file?: File) => {
    if (!file) return;
    void run(async () => {
      await api.post('/settings/firebase', await readJson(file, 'Firebase service account'));
      reload();
    }, 'Firebase server key saved');
  };
  const uploadApp = (file?: File) => {
    if (!file) return;
    void run(async () => {
      await api.post('/settings/firebase-app', await readJson(file, 'google-services.json'));
      reload();
    }, 'Android app settings saved');
  };
  const remove = () => run(async () => { await api.del('/settings/firebase'); reload(); }, 'Firebase server key removed');
  const removeApp = () => run(async () => { await api.del('/settings/firebase-app'); reload(); }, 'Android app settings removed');
  const test = () => run(() => api.post('/settings/firebase/test'), 'Test sent to your devices');
  const mismatch = firebase.connected && firebase.app_connected && firebase.project !== firebase.app_project;

  const fileButton = (label: string, onFile: (f?: File) => void) => (
    <label className="inline-flex h-9 cursor-pointer items-center rounded-lg border border-line px-3 text-sm font-medium text-ink hover:bg-surface-2">
      {label}
      <input type="file" accept=".json,application/json" className="sr-only" disabled={busy} onChange={(e) => { onFile(e.target.files?.[0]); e.target.value = ''; }} />
    </label>
  );

  return (
    <Card tone="info" className="max-w-3xl">
      <CardHeader tone="info" icon={<Bell size={16} />} title="Android app notifications" hint="Both files come from the same Firebase project. You can replace them here at any time, with no app update." />
      <div className="divide-y divide-line">
        <div className="flex flex-wrap items-center justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="font-medium text-ink">1. Server key (service account)</p>
            <p className="text-sm text-muted">{firebase.connected ? `Connected to project ${firebase.project}. Stored encrypted.` : 'Firebase → Project settings → Service accounts → Generate new private key.'}</p>
          </div>
          <div className="flex flex-wrap gap-2">
            {fileButton(firebase.connected ? 'Replace key' : 'Upload key', upload)}
            {firebase.connected && <Button busy={busy} onClick={remove}>Remove</Button>}
          </div>
        </div>
        <div className="flex flex-wrap items-center justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="font-medium text-ink">2. App settings (google-services.json)</p>
            <p className="text-sm text-muted">{firebase.app_connected ? `Connected to project ${firebase.app_project}. Phones pick this up the next time the app opens.` : 'Firebase → Project settings → Your apps → Android app com.archstone.connect → download google-services.json.'}</p>
          </div>
          <div className="flex flex-wrap gap-2">
            {fileButton(firebase.app_connected ? 'Replace file' : 'Upload file', uploadApp)}
            {firebase.app_connected && <Button busy={busy} onClick={removeApp}>Remove</Button>}
          </div>
        </div>
        {mismatch && <div className="p-4"><Notice>These two files are from different Firebase projects ({firebase.project} and {firebase.app_project}). Notifications will fail until both come from the same project.</Notice></div>}
        {firebase.connected && (
          <div className="space-y-2 p-4 text-sm">
            <Button busy={busy} onClick={test}>Send test to my phone</Button>
            {firebase.quiet.now && <Notice>Quiet hours are on now, so alerts stay in the bell and do not reach phones. Change this in the Alerts tab.</Notice>}
            <p className="pt-1 font-medium text-ink">Who gets notifications</p>
            <ul className="divide-y divide-line">
              {firebase.phones.map((p: any) => (
                <li key={p.name} className="flex items-center justify-between gap-3 py-1.5">
                  <span className="min-w-0 truncate">{p.name}</span>
                  <span className="flex shrink-0 flex-wrap justify-end gap-1">
                    {!!p.phones && <Badge tone="green">{p.phones} Android {p.phones === 1 ? 'app' : 'apps'}</Badge>}
                    {!!p.web_apps && <Badge tone="green">{p.web_apps} installed {p.web_apps === 1 ? 'app / browser' : 'apps / browsers'}</Badge>}
                    {!p.phones && !p.web_apps && <Badge tone="neutral">Not set up</Badge>}
                  </span>
                </li>
              ))}
            </ul>
            <p className="text-[13px] text-muted">
              Installed app (from the website) or browser: each person opens <b>My Account → Phone notifications → Turn on for this device</b> and allows notifications.
              Android APK: registers when they sign in to it. A device counts for the last person who turned it on.
            </p>
            {firebase.last && (
              <p className="text-[13px] text-muted">
                Last alert sent {dateTime(firebase.last.at)}: {firebase.last.sent} delivered to Firebase, {firebase.last.failed} failed.{firebase.last.error ? ` ${firebase.last.error}` : ''}
              </p>
            )}
          </div>
        )}
      </div>
    </Card>
  );
}

const randomKey = () => Array.from(crypto.getRandomValues(new Uint8Array(24)), (b) => b.toString(16).padStart(2, '0')).join('');

function ConnectionField({ field: f, value, removing, generated, onChange, onGenerate, onRemove }: {
  field: any; value: string; removing: boolean; generated: boolean;
  onChange: (value: string) => void; onGenerate: () => void; onRemove: (remove: boolean) => void;
}) {
  const hint = generated ? 'Copy this now. It is hidden once saved.' : f.on_server ? `Set on the server. Typing here replaces it.${f.hint ? ` ${f.hint}` : ''}` : f.hint;
  if (!f.secret) return <TextField label={f.label} hint={hint} placeholder={f.placeholder} spellCheck={false} value={value} onChange={(e) => onChange(e.target.value)} />;
  return (
    <div>
      <TextField label={f.label} hint={hint} type={generated ? 'text' : 'password'} autoComplete="new-password" spellCheck={false} disabled={removing}
        placeholder={removing ? 'Removed when you save' : f.is_set ? 'Saved. Leave blank to keep it.' : ''} value={value} onChange={(e) => onChange(e.target.value)} />
      {(f.generate || f.removable) && (
        <div className="mt-1 flex gap-1">
          {f.generate && !removing && <Button size="sm" variant="ghost" onClick={onGenerate}>Generate a key</Button>}
          {f.removable && <Button size="sm" variant="ghost" onClick={() => onRemove(!removing)}>{removing ? 'Keep it' : 'Remove'}</Button>}
        </div>
      )}
    </div>
  );
}

function ConnectionForm({ item, onClose, onSaved }: { item: any; onClose: () => void; onSaved: () => void }) {
  const [values, setValues] = useState<Record<string, string>>(() => Object.fromEntries(item.fields.filter((f: any) => !f.secret).map((f: any) => [f.key, f.value])));
  const [clear, setClear] = useState<string[]>([]);
  const [generated, setGenerated] = useState<string[]>([]);
  const { busy, run } = useAction();
  const set = (key: string, value: string) => setValues({ ...values, [key]: value });
  const save = async () => {
    const done = await run(() => api.put(`/connections/${item.key}`, { values, clear }), 'Connection saved');
    if (done) onSaved();
  };
  return (
    <Modal title={item.name} onClose={onClose}>
      <div className="space-y-3">
        {item.address && (
          <div>
            <p className="text-sm font-medium text-ink">{item.address_label}</p>
            <div className="mt-1 flex items-center gap-2">
              <code className="min-w-0 flex-1 rounded-lg bg-surface-2 px-2.5 py-2 text-[13px] break-all text-body">{item.address}</code>
              <IconButton label="Copy address" onClick={() => run(() => navigator.clipboard.writeText(item.address), 'Copied')}><Copy size={16} /></IconButton>
            </div>
          </div>
        )}
        {item.fields.map((f: any) => (
          <ConnectionField key={f.key} field={f} value={values[f.key] ?? ''} removing={clear.includes(f.key)} generated={generated.includes(f.key)}
            onChange={(value) => { set(f.key, value); setGenerated(generated.filter((k) => k !== f.key)); }}
            onGenerate={() => { set(f.key, randomKey()); setGenerated([...generated, f.key]); }}
            onRemove={(remove) => { setClear(remove ? [...clear, f.key] : clear.filter((k) => k !== f.key)); set(f.key, ''); }} />
        ))}
        <p className="text-[13px] text-muted">Keys are encrypted when saved and are not shown again. Changes work straight away.</p>
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" busy={busy} onClick={save}>Save</Button>
        </div>
      </div>
    </Modal>
  );
}

type AiChoice = 'auto' | 'claude' | 'gemini';
const AI_WORDS: Record<string, string> = { claude: 'Claude', gemini: 'Gemini' };

/** One switch for which AI answers everywhere in the CRM. */
function AiSwitch({ canEdit }: { canEdit: boolean }) {
  const { data, reload } = useApi<{ choice: AiChoice; using: 'claude' | 'gemini' | null; claude: boolean; gemini: boolean }>('/ai-provider');
  const { busy, run } = useAction();
  if (!data) return null;
  const pick = async (choice: AiChoice) => {
    if (choice === data.choice) return;
    const done = await run(() => api.put('/ai-provider', { choice }), 'AI choice saved');
    if (done) void reload();
  };
  const missing = data.choice !== 'auto' && !data[data.choice];
  return (
    <Card tone="violet" className="mb-4 max-w-3xl">
      <CardHeader tone="violet" icon={<Sparkles size={16} />} title="Which AI to use" hint="For the AI assistant, lead summaries, WhatsApp drafts, the morning brief, the AI marketing team and call summaries." />
      <div className="space-y-2 px-4 pb-4">
        {canEdit ? (
          <Segmented<AiChoice> label="Which AI to use" value={data.choice} onChange={(v) => void pick(v)} options={[
            { value: 'auto', label: 'Automatic' }, { value: 'claude', label: 'Claude' }, { value: 'gemini', label: 'Gemini' },
          ]} />
        ) : <p className="text-sm text-ink">{data.choice === 'auto' ? 'Automatic' : AI_WORDS[data.choice]}</p>}
        <p className="text-[13px] text-muted">
          {busy ? 'Saving…' : data.using ? <>Now using <span className="font-medium text-ink">{AI_WORDS[data.using]}</span>.</> : 'No AI key is set yet, so AI is off.'}
          {data.choice === 'auto' && ' Automatic uses Claude when its key is set, otherwise Gemini.'}
        </p>
        {missing && <Notice>{AI_WORDS[data.choice]} has no key yet, so the CRM uses {data.using ? AI_WORDS[data.using] : 'nothing'} for now. Add the key below.</Notice>}
        <p className="text-[13px] text-muted">Turning call recordings into text always needs Gemini, because Claude cannot listen to audio.</p>
      </div>
    </Card>
  );
}

function Integrations({ items, reload }: { items: any[]; reload: () => void }) {
  const [editing, setEditing] = useState<any>(null);
  const canEdit = items.some((i) => i.fields);
  return (
    <>
    <AiSwitch canEdit={canEdit} />
    <Card tone="brand" className="max-w-3xl">
      <CardHeader icon={<Plug size={16} />} title="Connections" hint={canEdit ? 'Add or change each connection here. No restart is needed.' : 'Only an administrator can change these.'} />
      <ul className="divide-y divide-line">
        {items.map((i) => (
          <li key={i.key} className="flex flex-wrap items-center gap-3 px-4 py-3">
            {i.connected ? <CircleCheck size={20} className="shrink-0 text-emerald-700 dark:text-emerald-400" /> : <CircleDashed size={20} className="shrink-0 text-muted" />}
            <div className="min-w-0 flex-1 basis-48">
              <p className="font-medium text-ink">{i.name}</p>
              <p className="truncate text-[13px] text-muted">{i.detail}</p>
            </div>
            <div className="flex shrink-0 items-center gap-2 max-sm:w-full max-sm:justify-end">
              <Badge tone={i.connected ? 'green' : 'neutral'}>{i.connected ? 'Connected' : 'Not connected'}</Badge>
              {i.fields && <Button size="sm" onClick={() => setEditing(i)}>{i.connected ? 'Edit' : 'Set up'}</Button>}
            </div>
          </li>
        ))}
      </ul>
      {editing && <ConnectionForm item={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); reload(); }} />}
    </Card>
    </>
  );
}

function Automations({ items, reload }: { items: any[]; reload: () => void }) {
  const { run } = useAction();
  const toggle = async (a: any) => {
    await run(() => api.put(`/automations/${a.key}`, { enabled: !a.enabled, template_id: a.template_id }));
    reload();
  };
  return (
    <Card className="max-w-3xl">
      <ul className="divide-y divide-line">
        {items.map((a) => (
          <li key={a.key} className="flex items-center gap-3 px-4 py-3">
            <div className="min-w-0 flex-1">
              <p className="font-medium text-ink">{a.name}</p>
              <p className="text-[13px] text-muted">{a.description}</p>
              {a.template_name && <p className="text-xs text-muted">Template: {a.template_name} ({a.template_status})</p>}
            </div>
            <button role="switch" aria-checked={!!a.enabled} aria-label={a.name} onClick={() => toggle(a)}
              className={cx('relative h-6 w-11 shrink-0 rounded-full transition-colors', a.enabled ? 'bg-brand' : 'bg-line')}>
              <span className={cx('absolute top-0.5 left-0.5 size-5 rounded-full bg-white shadow transition-transform', a.enabled && 'translate-x-5')} />
            </button>
          </li>
        ))}
      </ul>
    </Card>
  );
}

// ---------- Calls and AI ----------

const megabytes = (bytes: number) => (bytes >= 1073741824 ? `${(bytes / 1073741824).toFixed(1)} GB` : `${(bytes / 1048576).toFixed(1)} MB`);
const hourLabel = (h: number) => (h === 24 ? '12 midnight' : h === 0 ? '12 am' : h === 12 ? '12 noon' : `${h % 12} ${h < 12 ? 'am' : 'pm'}`);

/** A yes-or-no step in front of changes that are hard to undo or that cost money. */
function ConfirmChange({ title, lines, busy, onConfirm, onClose }: { title: string; lines: string[]; busy: boolean; onConfirm: () => void; onClose: () => void }) {
  return (
    <Modal title={title} onClose={onClose}>
      <ul className="list-disc space-y-1.5 pl-5 text-sm text-ink">{lines.map((l) => <li key={l}>{l}</li>)}</ul>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="primary" busy={busy} onClick={onConfirm}>Yes, save</Button>
      </div>
    </Modal>
  );
}

/** Which calls the company phones send, how they upload, how long recordings are kept, and how much space they use. */
function CallSyncSettings({ onSaved }: { onSaved: () => void }) {
  const { data, error, loading, reload } = useApi('/call-settings');
  const [f, setF] = useState<any>(null);
  const [confirming, setConfirming] = useState<string[] | null>(null);
  const { busy, run } = useAction();
  // The form takes the server's values when they first arrive, and again after each save.
  // It must not be refilled from the copy loaded before the save, or it would show the old values.
  const takeServerValues = useRef(true);
  useEffect(() => {
    if (!data || !takeServerValues.current) return;
    takeServerValues.current = false;
    setF({ ...data.policy, limited_hours: Boolean(data.policy.upload_hours), hours: data.policy.upload_hours ?? { start: 9, end: 21 }, retention_days: data.retention_days, offline_minutes: data.offline_minutes });
  }, [data]);
  if (loading || (!f && !error)) return <Spinner />;
  if (error || !f || !data) return <ErrorNote>{error || 'The call settings could not be loaded.'}</ErrorNote>;

  const num = (k: string) => ({ type: 'number', value: f[k], onChange: (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value === '' ? '' : Number(e.target.value) }) });
  const save = async () => {
    const body = {
      scope: f.scope, upload_network: f.upload_network, max_upload_mb: Number(f.max_upload_mb), concurrent_uploads: Number(f.concurrent_uploads),
      upload_hours: f.limited_hours ? { start: Number(f.hours.start), end: Number(f.hours.end) } : null,
      sync_interval_minutes: Number(f.sync_interval_minutes), lookback_days: Number(f.lookback_days), min_app_version_code: Number(f.min_app_version_code),
      record_incoming: Boolean(f.record_incoming ?? true),
      record_outgoing: Boolean(f.record_outgoing ?? true),
      auto_callback_task_on_missed: Boolean(f.auto_callback_task_on_missed ?? false),
      daily_call_target: Number(f.daily_call_target ?? 50),
      daily_talk_minutes_target: Number(f.daily_talk_minutes_target ?? 120),
      retention_days: Number(f.retention_days), offline_minutes: Number(f.offline_minutes),
      // Only an admin may turn "Call recording upload"; for anyone else it is left out, so the server keeps it as it is.
      ...(data.can_switch_recordings ? { recordings_enabled: f.recordings_enabled !== false } : {}),
    };
    const done = await run(() => api.put('/call-settings', body), 'Call settings saved');
    setConfirming(null);
    if (done) { takeServerValues.current = true; await reload(); onSaved(); }
  };
  const ask = () => {
    const lines: string[] = [];
    const days = Number(f.retention_days);
    if (f.scope === 'all' && data.policy.scope !== 'all') lines.push('Every call on the company phones will be listed in the CRM, and its recording uploaded when the phone makes one. This includes calls that were not started from the CRM. Employees see a notice about this in the phone app.');
    if (data.can_switch_recordings && f.recordings_enabled === false && data.policy.recordings_enabled !== false) lines.push('Call recordings will no longer be uploaded from the company phones. Calls are still synced and listed. Recordings already in the CRM are kept.');
    if (days > 0 && (data.retention_days === 0 || days < data.retention_days)) lines.push(`Recordings older than ${days} ${days === 1 ? 'day' : 'days'} will be deleted in the next nightly clean-up. Deleted recordings cannot be brought back.`);
    if (lines.length) setConfirming(lines); else void save();
  };
  const s = data.storage;
  const used = s.bytes + s.parked_bytes;

  return (
    <>
      <Card className="max-w-3xl space-y-5 p-4">
        <section className="space-y-2">
          <h2 className="text-[15px] font-semibold">Which calls are synced</h2>
          {([['crm_only', 'Only calls started from the CRM Call button', 'Other calls on the phone are not sent to the CRM.'],
            ['all', 'Every call on company phones', 'Incoming, outgoing and missed calls are all listed. Calls from numbers that match no lead wait in the review queue on the Calls page.']] as const).map(([value, label, hint]) => (
            <label key={value} className="flex cursor-pointer items-start gap-2 text-sm">
              <input type="radio" name="call-scope" className="mt-1 accent-[var(--brand)]" checked={f.scope === value} onChange={() => setF({ ...f, scope: value })} />
              <span><span className="font-medium text-ink">{label}</span><span className="block text-xs text-muted">{hint}</span></span>
            </label>
          ))}
          <div className="rounded-lg bg-surface-2 px-3 py-2 text-[13px]">
            <p className="text-muted">Employees see this notice in the phone app today{f.scope !== data.policy.scope ? ' (it changes when you save)' : ''}:</p>
            <p className="mt-0.5 text-ink">{data.notice}</p>
          </div>
          <p className="text-xs text-muted">Call sync never records calls itself and never uses the microphone. It never deletes anything from the phone. The phone's own dialer makes the recording.</p>
        </section>

        <section className="space-y-2">
          <h2 className="text-[15px] font-semibold">Call recording upload</h2>
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" className="mt-1 accent-[var(--brand)]" disabled={!data.can_switch_recordings}
              checked={f.recordings_enabled !== false} onChange={(e) => setF({ ...f, recordings_enabled: e.target.checked })} />
            <span>
              <span className="font-medium text-ink">Upload call recordings from company phones</span>
              <span className="block text-xs text-muted">When off, calls still sync and are listed, but recording files stay on the phones. Employees see "Recording upload is off (admin)" in the app.</span>
            </span>
          </label>
          {!data.can_switch_recordings && <p className="text-xs text-muted">Only an admin can switch this on or off.</p>}
          <p className="text-xs text-muted">Call sync is for employees only. Admins are never synced or recorded, and their phones cannot sign in to call sync.</p>
        </section>

        <section className="space-y-3">
          <h2 className="text-[15px] font-semibold">Uploads from the phones</h2>
          <div className="grid gap-3 sm:grid-cols-2">
            <SelectField label="Upload recordings over" value={f.upload_network} onChange={(e) => setF({ ...f, upload_network: e.target.value })}>
              <option value="any">Wi-Fi or mobile data</option>
              <option value="wifi_only">Wi-Fi only</option>
            </SelectField>
            <TextField label="Largest recording (MB)" hint={`Bigger files stay on the phone and are shown as too large. The most the server accepts is ${data.max_upload_mb_limit} MB.`} min={1} max={data.max_upload_mb_limit} {...num('max_upload_mb')} />
            <SelectField label="Uploads at the same time, per phone" value={f.concurrent_uploads} onChange={(e) => setF({ ...f, concurrent_uploads: Number(e.target.value) })}>
              {[1, 2, 3].map((n) => <option key={n} value={n}>{n}</option>)}
            </SelectField>
            <TextField label="Check for new calls every (minutes)" hint="15 to 360. Phones also sync soon after a call ends, when Android allows it." min={15} max={360} {...num('sync_interval_minutes')} />
            <TextField label="Look back for calls (days)" hint="1 to 30. How far back a newly signed-in phone reads its call list." min={1} max={30} {...num('lookback_days')} />
            <TextField label="Oldest app version allowed (version code)" hint="0 allows every version. Older apps are told to update." min={0} max={100000} {...num('min_app_version_code')} />
          </div>
          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" className="accent-[var(--brand)]" checked={f.limited_hours} onChange={(e) => setF({ ...f, limited_hours: e.target.checked })} />
            Upload recordings only during set hours (India time)
          </label>
          {f.limited_hours && (
            <div className="grid max-w-md grid-cols-2 gap-3">
              <SelectField label="From" value={f.hours.start} onChange={(e) => setF({ ...f, hours: { ...f.hours, start: Number(e.target.value) } })}>
                {Array.from({ length: 24 }, (_, h) => <option key={h} value={h}>{hourLabel(h)}</option>)}
              </SelectField>
              <SelectField label="Until" hint="Must be later than From, on the same day." value={f.hours.end} onChange={(e) => setF({ ...f, hours: { ...f.hours, end: Number(e.target.value) } })}>
                {Array.from({ length: 24 }, (_, h) => h + 1).map((h) => <option key={h} value={h}>{hourLabel(h)}</option>)}
              </SelectField>
            </div>
          )}
          <p className="text-xs text-muted">The call list itself is small and always syncs. These rules are for recording files.</p>
        </section>

        <section className="space-y-3">
          <h2 className="text-[15px] font-semibold">Recording direction & missed-call follow-up</h2>
          <div className="space-y-2 text-sm">
            <label className="flex items-center gap-2">
              <input type="checkbox" className="accent-[var(--brand)]" checked={Boolean(f.record_incoming ?? true)} onChange={(e) => setF({ ...f, record_incoming: e.target.checked })} />
              Upload recordings for incoming calls
            </label>
            <label className="flex items-center gap-2">
              <input type="checkbox" className="accent-[var(--brand)]" checked={Boolean(f.record_outgoing ?? true)} onChange={(e) => setF({ ...f, record_outgoing: e.target.checked })} />
              Upload recordings for outgoing calls
            </label>
            <label className="flex items-center gap-2">
              <input type="checkbox" className="accent-[var(--brand)]" checked={Boolean(f.auto_callback_task_on_missed ?? false)} onChange={(e) => setF({ ...f, auto_callback_task_on_missed: e.target.checked })} />
              Automatically create a follow-up "Call back" task when a known lead's call is missed
            </label>
          </div>
          <div className="grid gap-3 sm:grid-cols-2">
            <TextField label="Daily calls target per employee" hint="Shown on the Overview employee table (0 hides the target)." min={0} max={500} {...num('daily_call_target')} />
            <TextField label="Daily talk-time target (minutes)" hint="Shown on the Overview employee table (0 hides the target)." min={0} max={720} {...num('daily_talk_minutes_target')} />
          </div>
        </section>

        <section className="space-y-3">
          <h2 className="text-[15px] font-semibold">Keeping recordings</h2>
          <div className="grid gap-3 sm:grid-cols-2">
            <TextField label="Keep call recordings for (days)" hint="0 keeps them for ever. Older recordings are deleted each night. This is the same setting as on the Rules tab." min={0} max={3650} {...num('retention_days')} />
            <TextField label="Show a phone as offline after (minutes)" hint="30 to 1440. Used on the Calls page." min={30} max={1440} {...num('offline_minutes')} />
          </div>
        </section>

        <Button variant="primary" busy={busy} onClick={ask}>Save call settings</Button>
      </Card>

      <Card tone="info" className="max-w-3xl">
        <CardHeader tone="info" icon={<Cloud size={16} />} title="Storage" hint="Recordings are kept encrypted on the server's own disk. They have no public link." />
        <dl className="grid gap-x-6 gap-y-2 px-4 pb-4 text-sm sm:grid-cols-2">
          <div><dt className="text-muted">Recordings filed on leads</dt><dd className="font-medium text-ink">{s.recordings.toLocaleString('en-IN')} · {megabytes(s.bytes)}</dd></div>
          <div><dt className="text-muted">Recordings waiting for review</dt><dd className="font-medium text-ink">{s.parked.toLocaleString('en-IN')} · {megabytes(s.parked_bytes)}</dd></div>
          <div><dt className="text-muted">Space used by recordings</dt><dd className="font-medium text-ink">{megabytes(used)}{s.limit_mb ? ` (the limit for all uploads is ${megabytes(s.limit_mb * 1048576)})` : ''}</dd></div>
          <div><dt className="text-muted">Free space on the server disk</dt><dd className="font-medium text-ink">{s.disk_free_bytes ? megabytes(s.disk_free_bytes) : 'Could not be read on this server'}</dd></div>
          <div><dt className="text-muted">Company phones signed in</dt><dd className="font-medium text-ink">{data.devices.active}</dd></div>
          <div><dt className="text-muted">Phones still on older settings</dt><dd className="font-medium text-ink">{data.devices.on_old_policy}{data.devices.on_old_policy ? ' · they pick up the new settings at their next sync' : ''}</dd></div>
        </dl>
        <p className="border-t border-line px-4 py-3 text-[13px] text-muted">Recordings are not part of the backup download on the Integrations tab. Back up the server's data folder as well.</p>
      </Card>

      {confirming && <ConfirmChange title="Please confirm" lines={confirming} busy={busy} onConfirm={save} onClose={() => setConfirming(null)} />}
    </>
  );
}

const AI_LANGUAGES: [string, string][] = [['en', 'English'], ['hi', 'Hindi'], ['mr', 'Marathi']];

/** AI transcription and analysis of call recordings: on or off, which service, and the daily limits that cap the cost. */
function CallAiSettings({ openConnections }: { openConnections: () => void }) {
  const { data, error, loading, reload } = useApi('/call-ai/settings');
  const [f, setF] = useState<any>(null);
  const [confirming, setConfirming] = useState<string[] | null>(null);
  const { busy, run } = useAction();
  // As above: the form is refilled only from what the server sends back after a save.
  const takeServerValues = useRef(true);
  useEffect(() => {
    if (!data || !takeServerValues.current) return;
    takeServerValues.current = false;
    setF(data.settings);
  }, [data]);
  if (loading || (!f && !error)) return <Spinner />;
  if (error || !f || !data) {
    return (
      <Card className="max-w-3xl p-4">
        <h2 className="text-[15px] font-semibold">AI call analysis</h2>
        <div className="mt-2"><ErrorNote>The AI settings could not be loaded, so nothing can be changed here. {error}</ErrorNote></div>
      </Card>
    );
  }
  const st = data.status;
  // "Set up" means a key is saved (or this is demo mode). "Ready" also needs analysis not to be switched off.
  const available = Boolean(st.transcription?.available);
  const num = (k: string) => ({ type: 'number', value: f[k], onChange: (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value === '' ? '' : Number(e.target.value) }) });
  const check = (k: string, text: string, hint: string) => (
    <label className="flex items-start gap-2 text-sm">
      <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={Boolean(f[k])} onChange={(e) => setF({ ...f, [k]: e.target.checked })} />
      <span>{text}<span className="block text-xs text-muted">{hint}</span></span>
    </label>
  );
  const languages: string[] = f.languages ?? [];
  const save = async () => {
    const body = {
      mode: f.mode, analysis_provider: f.analysis_provider, transcribe_model: String(f.transcribe_model ?? '').trim(),
      max_call_minutes: Number(f.max_call_minutes), max_minutes_per_day: Number(f.max_minutes_per_day), min_call_seconds: Number(f.min_call_seconds),
      languages, whatsapp_drafts: Boolean(f.whatsapp_drafts), task_suggestions: Boolean(f.task_suggestions),
    };
    const done = await run(() => api.put('/call-ai/settings', body), 'AI settings saved');
    setConfirming(null);
    if (done) { takeServerValues.current = true; await reload(); }
  };
  const ask = () => {
    if (f.mode === 'auto' && data.settings.mode !== 'auto') {
      setConfirming([
        `From now on every new call recording filed on a lead is sent to the AI service by itself, up to ${f.max_minutes_per_day} minutes of audio a day.`,
        'The AI service charges for this. Check the price pages of Google and Anthropic.',
        'The AI still only suggests. It does not change leads and it sends nothing to customers.',
      ]);
    } else void save();
  };
  const service = (x?: { available: boolean; provider: string | null; model: string }) => (x?.available ? `${x.provider === 'claude' ? 'Claude' : x.provider === 'gemini' ? 'Gemini' : x.provider === 'simulated' ? 'Sample results (demo mode)' : x.provider ?? 'Ready'}${x.model ? ` · ${x.model}` : ''}` : 'Not set up');

  return (
    <>
      <Card className="max-w-3xl space-y-5 p-4">
        <section className="space-y-2">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="text-[15px] font-semibold">AI call analysis</h2>
            <Badge tone={st.ready ? 'green' : 'neutral'}>{!available ? 'Not set up' : st.mode === 'off' ? 'Off' : st.mode === 'auto' ? 'On, automatic' : 'On, manual'}</Badge>
            {st.simulated && <Badge tone="amber">Demo mode: sample results only</Badge>}
          </div>
          {available
            ? <p className="text-sm text-muted">{st.message}</p>
            : <Notice>{st.message || 'AI is not set up.'} <button type="button" className="underline" onClick={openConnections}>Open Integrations</button> to add the key. Keys are stored encrypted on the server and never reach the browser or the phone app.</Notice>}
          <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
            <div><dt className="text-muted">Transcription (audio to text)</dt><dd className="font-medium text-ink">{service(st.transcription)}</dd></div>
            <div><dt className="text-muted">Analysis (summary and suggestions)</dt><dd className="font-medium text-ink">{service(st.analysis)}</dd></div>
            {st.usage_today && <div><dt className="text-muted">Used today</dt><dd className="font-medium text-ink">{st.usage_today.audio_minutes} of {st.usage_today.limit_minutes} minutes · {st.usage_today.calls} {st.usage_today.calls === 1 ? 'call' : 'calls'}</dd></div>}
            {st.queue && <div><dt className="text-muted">Queue now</dt><dd className="font-medium text-ink">{st.queue.queued} waiting · {st.queue.running} running · {st.queue.failed} failed</dd></div>}
          </dl>
        </section>

        <section className="space-y-3">
          <h2 className="text-[15px] font-semibold">When the AI runs</h2>
          {([['off', 'Off', 'No recording is sent to an AI service.'],
            ['manual', 'Manual', 'Only when someone taps Analyse on a call.'],
            ['auto', 'Automatic', 'Every new recording filed on a lead, within the limits below.']] as const).map(([value, label, hint]) => (
            <label key={value} className="flex cursor-pointer items-start gap-2 text-sm">
              <input type="radio" name="call-ai-mode" className="mt-1 accent-[var(--brand)]" checked={f.mode === value} onChange={() => setF({ ...f, mode: value })} />
              <span><span className="font-medium text-ink">{label}</span><span className="block text-xs text-muted">{hint}</span></span>
            </label>
          ))}
        </section>

        <section className="space-y-3">
          <h2 className="text-[15px] font-semibold">AI service</h2>
          <div className="grid gap-3 sm:grid-cols-2">
            <SelectField label="Analysis by" hint="Transcription always uses Gemini, because Claude cannot listen to audio." value={f.analysis_provider} onChange={(e) => setF({ ...f, analysis_provider: e.target.value })}>
              <option value="auto">Automatic: Claude when it has a key, otherwise Gemini</option>
              <option value="claude">Claude</option>
              <option value="gemini">Gemini</option>
            </SelectField>
            <TextField label="Gemini model for transcription" hint="Leave empty to use the Gemini model set in Integrations." spellCheck={false} maxLength={60} value={f.transcribe_model ?? ''} onChange={(e) => setF({ ...f, transcribe_model: e.target.value })} />
          </div>
          <fieldset>
            <legend className="text-[13px] font-medium">Languages spoken on calls</legend>
            <div className="mt-1 flex flex-wrap gap-x-4 gap-y-1">
              {AI_LANGUAGES.map(([code, label]) => (
                <label key={code} className="flex items-center gap-2 text-sm">
                  <input type="checkbox" className="accent-[var(--brand)]" checked={languages.includes(code)}
                    onChange={(e) => setF({ ...f, languages: e.target.checked ? [...languages, code] : languages.filter((x) => x !== code) })} />
                  {label}
                </label>
              ))}
            </div>
          </fieldset>
        </section>

        <section className="space-y-3">
          <h2 className="text-[15px] font-semibold">Limits that cap the cost</h2>
          <div className="grid gap-3 sm:grid-cols-3">
            <TextField label="Longest call (minutes)" hint="Longer calls are not analysed. 120 at most." min={1} max={120} {...num('max_call_minutes')} />
            <TextField label="Most audio a day (minutes)" hint="When reached, AI waits until tomorrow." min={1} {...num('max_minutes_per_day')} />
            <TextField label="Shortest call (seconds)" hint="Shorter calls are skipped in automatic mode. 0 to 600." min={0} max={600} {...num('min_call_seconds')} />
          </div>
        </section>

        <section className="space-y-2">
          <h2 className="text-[15px] font-semibold">Suggestions for the team</h2>
          {check('task_suggestions', 'Suggest follow-ups from the call', 'A person must press Create follow-up. Nothing is added by itself.')}
          {check('whatsapp_drafts', 'Draft a WhatsApp message when the customer asked for one', 'A person reads it, can change it, and must confirm before it is sent through the normal WhatsApp rules.')}
        </section>

        <Button variant="primary" busy={busy} disabled={!languages.length} onClick={ask}>Save AI settings</Button>
      </Card>
      {confirming && <ConfirmChange title="Switch on automatic AI?" lines={confirming} busy={busy} onConfirm={save} onClose={() => setConfirming(null)} />}
    </>
  );
}

function CallsAndAi({ onSaved, openConnections }: { onSaved: () => void; openConnections: () => void }) {
  return (
    <div className="space-y-3">
      <CallSyncSettings onSaved={onSaved} />
      <CallAiSettings openConnections={openConnections} />
    </div>
  );
}

export default function Settings() {
  // ?tab=Features opens that tab, for example from the "switched off" page.
  const [params] = useSearchParams();
  const [tab, setTab] = useState<(typeof TABS)[number] | null>(() => TABS.find((t) => t === params.get('tab')) ?? null);
  const { data, error, loading, reload } = useApi('/settings');
  if (loading) return <Spinner />;
  if (error || !data) return <Page><ErrorNote>{error}</ErrorNote></Page>;
  const tabs = TABS.filter((t) => !['Features', 'Mobile app'].includes(t) || data.is_admin); // Administrators only.
  const current = tab && tabs.includes(tab) ? tab : tabs[0];
  const group = TAB_GROUPS.find((g) => g.tabs.includes(current)) ?? TAB_GROUPS[0];
  const groups = TAB_GROUPS.map((g) => ({ ...g, tabs: g.tabs.filter((t) => tabs.includes(t)) })).filter((g) => g.tabs.length);
  return (
    <Page>
      <PageHeader band icon={<SettingsIcon size={22} />} title="Settings" subtitle="Rules, alerts, connections and security for the whole team." />
      {/* Phones: one list of every tab. Larger screens: three groups, then that group's tabs. */}
      <div className="mb-4 sm:hidden">
        <Select aria-label="Settings section" value={current} onChange={(e) => setTab(e.target.value as (typeof TABS)[number])}>
          {groups.map((g) => <optgroup key={g.label} label={g.label}>{g.tabs.map((t) => <option key={t} value={t}>{t}</option>)}</optgroup>)}
        </Select>
      </div>
      <div className="mb-4 max-sm:hidden">
        {groups.length > 1 && (
          <div className="mb-2 max-w-xl">
            <Segmented label="Settings group" value={group.label} onChange={(g) => { const next = groups.find((x) => x.label === g); if (next) setTab(next.tabs[0]); }}
              options={groups.map((g) => ({ value: g.label, label: g.label }))} />
          </div>
        )}
        <Tabs label="Settings tabs" value={current} onChange={setTab} tabs={(groups.find((g) => g.label === group.label)?.tabs ?? tabs).map((t) => ({ value: t, label: t }))} />
      </div>
      {current === 'Features' && <FeatureSwitches />}
      {current === 'Mobile app' && <MobileAppSettings />}
      {current === 'Rules' && <><Rules initial={data.settings} />{data.is_admin && <ScoringCard />}</>}
      {current === 'Calls and AI' && <CallsAndAi onSaved={reload} openConnections={() => setTab('Integrations')} />}
      {current === 'Alerts' && <AlertRules initial={data.settings.alert_rules} onSaved={reload} />}
      {current === 'Sounds' && <AdminSounds />}
      {current === 'Workflows' && <Workflows />}
      {current === 'Labels' && <LabelSettings />}
      {current === 'Reports' && <ReportSchedule settings={data.settings} runs={data.report_runs} onSaved={reload} />}
      {current === 'Security' && <SecuritySettings />}
      {current === 'Deleted leads' && <DeletedLeads />}
      {current === 'Integrations' && (
        <div className="space-y-3">
          <Integrations items={data.integrations} reload={reload} />
          <ClaudeConnectorCard />
          <FirebaseCard firebase={data.firebase} reload={reload} />
          {data.is_admin && <BackupCard last={data.backup_download_last} reload={reload} />}
          <p className="text-[13px] text-muted">{data.backup_last ? `Last automatic backup: ${data.backup_last}.` : 'The first automatic backup runs shortly after start-up.'}{data.wa_quality ? ` WhatsApp quality update: ${data.wa_quality.event}.` : ''}</p>
        </div>
      )}
      {current === 'Automations' && <Automations items={data.automations} reload={reload} />}
      {current === 'Audit log' && <AuditLog />}
    </Page>
  );
}
