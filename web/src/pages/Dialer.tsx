import {
  ArrowLeft, Ban, CalendarClock, Clock, Download, Flame, Mail, MessageCircle, MessageSquareText, Phone, PhoneCall, PhoneForwarded, PhoneMissed, Shuffle, ThumbsDown, ThumbsUp, Upload, UserRoundX, Users, Wallet,
} from 'lucide-react';
import { useEffect, useState, type ReactNode } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { DISPOSITIONS, isLeadRole } from '../../../shared/domain.ts';
import { FilterBar, FilterPill, SearchBox, filterRows, optionsFrom, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { EraseButton } from '../components/Erase.tsx';
import {
  type Accent, Badge, Button, Card, CardLink, Empty, ErrorNote, IconChip, InlineLoader, Input, Modal, Notice, PageHeader, Progress, Ring, Segmented, Select, Spinner, SuccessTick, TempBadge, TextField, Textarea, cx, toneClass, useAction,
} from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { callSeconds, emailLink, placeCall, smsLink } from '../lib/calling.ts';
import { useCallCheck } from '../components/LeadFlags.tsx';
import { lakhs, localToUtc, parseCsv, prettyPhone, timeAgo } from '../lib/format.ts';

/** The fields a calling list can fill, and the column names that usually hold them. */
const LIST_FIELDS: { key: string; label: string; guess: RegExp; required?: boolean }[] = [
  { key: 'phone', label: 'Phone', guess: /^(phone|mobile|mobile_?no|mobile_?number|phone_?number|contact|contact_?no|number|whatsapp|cell)$/i, required: true },
  { key: 'name', label: 'Name', guess: /^(name|full_?name|customer|customer_?name|client|client_?name|lead_?name)$/i },
  { key: 'email', label: 'Email', guess: /^(e-?mail|email_?id|mail)$/i },
  { key: 'configuration', label: 'Configuration', guess: /^(config|configuration|bhk|unit|requirement)$/i },
  { key: 'budget_lakhs', label: 'Budget (lakhs)', guess: /^(budget|budget_?lakhs|budget_?\(lakhs\))$/i },
  { key: 'preferred_location', label: 'Location', guess: /^(location|area|city|locality|preferred_?location)$/i },
  { key: 'notes', label: 'Notes', guess: /^(notes?|remarks?|comments?)$/i },
];
/** The same rule the server uses, so the preview can mark numbers that will be rejected. */
const looksValid = (raw: string) => {
  const digits = raw.replace(/[^\d+]/g, '');
  const plain = digits.replace(/^\+/, '');
  return /^(0|91)?[6-9]\d{9}$/.test(plain) || (digits.startsWith('+') && /^\+\d{8,15}$/.test(digits));
};
const KINDS = [
  { value: 'CP', label: 'CP list' },
  { value: 'Database', label: 'Database' },
  { value: 'Event', label: 'Event' },
  { value: 'Other', label: 'Other' },
];
const numberBox = 'h-9 w-20 rounded-lg border border-line bg-surface px-2 text-right text-sm tabular-nums disabled:opacity-40';

function NewListModal({ onClose }: { onClose: () => void }) {
  const { data: people } = useApi('/directory');
  const { data: projects } = useApi('/projects');
  const [f, setF] = useState({ name: '', project_id: '', consent: '', kind: 'Database', idle: '0' });
  const [agents, setAgents] = useState<number[]>([]);
  const [counts, setCounts] = useState<Record<number, string>>({});
  const [raw, setRaw] = useState<Record<string, string>[]>([]);
  const [map, setMap] = useState<Record<string, string>>({});
  const [share, setShare] = useState<'rolling' | 'all'>('rolling');
  const [roll, setRoll] = useState({ batch: '50', below: '10', refill: '25' });
  const [fileError, setFileError] = useState('');
  const [report, setReport] = useState<any>(null);
  const { busy, run } = useAction();

  const columns = raw.length ? Object.keys(raw[0]) : [];
  const read = async (file?: File) => {
    if (!file) return;
    setFileError('');
    try {
      const parsed = /\.xlsx$/i.test(file.name) ? (await api.upload('/leads/parse-xlsx', file)).rows : parseCsv(await file.text());
      if (!parsed.length) throw new Error('The file has no rows under its header line.');
      const cols = Object.keys(parsed[0]);
      // Match columns by name; each column is used once.
      const guessed: Record<string, string> = {};
      for (const field of LIST_FIELDS) {
        const hit = cols.find((c) => field.guess.test(c) && !Object.values(guessed).includes(c));
        if (hit) guessed[field.key] = hit;
      }
      setRaw(parsed);
      setMap(guessed);
    } catch (e) {
      setRaw([]);
      setFileError((e as Error).message);
    }
  };
  // Only the matched columns are sent, under the CRM's own names.
  // Blank cells are left out, which keeps a 20,000-row file small enough to send.
  const rows = map.phone ? raw.map((r) => Object.fromEntries(LIST_FIELDS.filter((x) => map[x.key])
    .map((x) => [x.key, String(r[map[x.key]] ?? '').trim()]).filter(([k, v]) => v || k === 'phone'))) : [];
  const badInPreview = rows.filter((r) => !looksValid(r.phone ?? '')).length;
  const validKeys = rows.filter((r) => looksValid(r.phone ?? '')).map((r) => (r.phone ?? '').replace(/\D/g, '').slice(-10));
  const repeats = validKeys.length - new Set(validKeys).size; // same as the server: only valid numbers can repeat
  const rolling = share === 'rolling' ? { batch_size: Number(roll.batch) || 0, refill_below: Math.max(1, Number(roll.below) || 1), refill_size: Number(roll.refill) || 0 } : null;
  const rollingOk = !rolling || (rolling.batch_size >= 1 && rolling.refill_size >= 1);

  const submit = async () => {
    const r = await run(() => api.post('/dialer/lists', {
      name: f.name, kind: f.kind, project_id: f.project_id ? Number(f.project_id) : null, agent_ids: agents, rows, consent_source: f.consent || undefined,
      counts: share === 'all' ? Object.fromEntries(agents.filter((a) => Number(counts[a]) > 0).map((a) => [a, Number(counts[a])])) : undefined,
      rolling, idle_hours: Number(f.idle),
    }));
    if (r) setReport(r);
  };

  const callers = (people?.users ?? []).filter((u: any) => isLeadRole(u.role) && (!people?.team_ids || people.team_ids.includes(u.id)));
  const typed = agents.reduce((s, a) => s + (Number(counts[a]) || 0), 0);
  if (report) {
    return (
      <Modal title="List ready" onClose={onClose}>
        <ul className="space-y-1 text-sm">
          <li><b className="text-ink">{report.added}</b> contacts shared out now</li>
          {report.rolling && <li><b className="text-ink">{report.waiting}</b> waiting, handed out automatically as people work through theirs</li>}
          <li><b className="text-ink">{report.repeated_in_file}</b> repeats removed from the file</li>
          <li><b className="text-ink">{report.already_in_crm}</b> already in the CRM: owner kept, a new enquiry added to their lead</li>
          <li><b className="text-ink">{report.invalid}</b> invalid numbers removed</li>
        </ul>
        {report.rejected > 0 && (
          <a className="mt-3 inline-flex items-center gap-1.5 text-sm font-medium text-brand-ink underline" href={`/api/dialer/lists/${report.id}/rejected.csv`}>
            <Download size={15} />Download the {report.rejected} rows that were not added
          </a>
        )}
        {!!Object.keys(report.per_agent).length && (
          <ul className="mt-3 divide-y divide-line rounded-xl border border-line text-sm">
            {Object.entries(report.per_agent).map(([id, n]) => (
              <li key={id} className="flex justify-between px-3 py-1.5"><span>{callers.find((u: any) => String(u.id) === id)?.name ?? 'Someone'}</span><b className="tabular-nums text-ink">{String(n)}</b></li>
            ))}
          </ul>
        )}
        <div className="mt-3 flex justify-end"><Button variant="primary" onClick={onClose}>Done</Button></div>
      </Modal>
    );
  }
  return (
    <Modal title="New calling list" onClose={onClose} wide>
      <div className="space-y-4">
        <TextField label="List name" required placeholder="e.g. Property expo contacts" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} />
        <div className="space-y-3">
          <div>
            <p className="mb-1 text-[13px] font-medium">Type of list</p>
            <Segmented label="Type of list" value={f.kind} onChange={(v) => setF({ ...f, kind: v })} options={KINDS} />
          </div>
          <div>
            <p className="mb-1 text-[13px] font-medium">Project</p>
            <Select aria-label="Project" value={f.project_id} onChange={(e) => setF({ ...f, project_id: e.target.value })}>
              <option value="">No project</option>
              {projects?.projects.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
            </Select>
          </div>
        </div>

        <fieldset className="space-y-2">
          <legend className="mb-1 text-[13px] font-medium">File</legend>
          <input type="file" accept=".csv,.xlsx" aria-label="Excel or CSV file" className="block w-full text-sm" onChange={(e) => read(e.target.files?.[0])} />
          <p className="text-xs text-muted">Excel or CSV, up to 20,000 rows. Repeats and invalid numbers are removed and listed for download.</p>
          {fileError && <ErrorNote>{fileError}</ErrorNote>}
        </fieldset>

        {!!raw.length && (
          <fieldset>
            <legend className="mb-1 text-[13px] font-medium">Match the columns</legend>
            <p className="mb-2 text-xs text-muted">{raw.length} rows found. Pick which column holds each detail. Only Phone is needed.</p>
            <div className="grid gap-2 sm:grid-cols-2">
              {LIST_FIELDS.map((x) => (
                <label key={x.key} className="flex items-center gap-2 text-sm">
                  <span className="w-32 shrink-0 text-muted">{x.label}{x.required && <span className="text-danger-ink"> *</span>}</span>
                  <Select aria-label={`Column for ${x.label}`} value={map[x.key] ?? ''} onChange={(e) => setMap({ ...map, [x.key]: e.target.value })}>
                    <option value="">{x.required ? 'Choose a column' : 'Not in this file'}</option>
                    {columns.map((c) => <option key={c} value={c}>{c}</option>)}
                  </Select>
                </label>
              ))}
            </div>
            {!map.phone ? <p className="mt-2 text-sm text-danger-ink">Choose the column that holds the phone numbers.</p> : (
              <>
                <div className="scroll-thin mt-3 overflow-x-auto rounded-xl border border-line">
                  <table className="w-full text-left text-[13px]">
                    <thead className="bg-surface-2 text-muted"><tr>{LIST_FIELDS.filter((x) => map[x.key]).map((x) => <th key={x.key} className="px-3 py-1.5 font-medium">{x.label}</th>)}</tr></thead>
                    <tbody className="divide-y divide-line">
                      {rows.slice(0, 5).map((r, i) => (
                        <tr key={i}>{LIST_FIELDS.filter((x) => map[x.key]).map((x) => (
                          <td key={x.key} className={cx('max-w-48 truncate px-3 py-1.5', x.key === 'phone' && !looksValid(r.phone ?? '') && 'text-danger-ink')}>{r[x.key] || '—'}</td>
                        ))}</tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <p className="mt-2 text-xs text-muted">
                  First 5 rows shown. About {badInPreview} invalid number{badInPreview === 1 ? '' : 's'} and {repeats} repeat{repeats === 1 ? '' : 's'} in the file. Numbers already in the CRM keep their owner and get a new enquiry note.
                </p>
              </>
            )}
          </fieldset>
        )}

        <fieldset>
          <legend className="mb-1 text-[13px] font-medium">How to share the numbers</legend>
          <div className="space-y-2 text-sm">
            <label className="flex items-start gap-2">
              <input type="radio" name="share" className="mt-1 accent-[var(--brand)]" checked={share === 'rolling'} onChange={() => setShare('rolling')} />
              <span><b className="text-ink">Rolling (recommended).</b> Everyone starts with a batch and gets more as they work through it, so fast callers never wait and nobody sits on a pile.</span>
            </label>
            {share === 'rolling' && (
              <div className="ml-6 flex flex-wrap items-center gap-x-2 gap-y-2 text-sm text-muted">
                Start with <input type="number" min="1" aria-label="Numbers each person starts with" className={numberBox} value={roll.batch} onChange={(e) => setRoll({ ...roll, batch: e.target.value })} /> each.
                Top up <input type="number" min="1" aria-label="Numbers added in each top-up" className={numberBox} value={roll.refill} onChange={(e) => setRoll({ ...roll, refill: e.target.value })} />
                when someone has fewer than <input type="number" min="1" aria-label="Top up when untouched numbers fall below" className={numberBox} value={roll.below} onChange={(e) => setRoll({ ...roll, below: e.target.value })} /> untouched.
              </div>
            )}
            <label className="flex items-start gap-2">
              <input type="radio" name="share" className="mt-1 accent-[var(--brand)]" checked={share === 'all'} onChange={() => setShare('all')} />
              <span><b className="text-ink">All at once.</b> Every number is shared out now, by the counts you type or equally.</span>
            </label>
          </div>
        </fieldset>

        <label className="flex flex-wrap items-center gap-2 text-sm">
          <span className="text-[13px] font-medium">If someone stops working the list</span>
          <Select aria-label="Move untouched numbers when someone is idle" value={f.idle} onChange={(e) => setF({ ...f, idle: e.target.value })} className="w-auto">
            <option value="0">Move their untouched numbers only when switched off</option>
            <option value="2">Also after 2 idle office hours</option>
            <option value="4">Also after 4 idle office hours</option>
            <option value="8">Also after a full idle office day</option>
          </Select>
        </label>

        <fieldset>
          <legend className="mb-1 text-[13px] font-medium">Who gets these numbers</legend>
          <p className="mb-2 text-xs text-muted">{share === 'all' ? 'Type how many each person gets, or leave it empty. Anything beyond the counts is shared equally.' : 'Tick the people working this list. You can add or take people off later.'}</p>
          <div className="scroll-thin max-h-60 space-y-1 overflow-y-auto">
            {callers.map((u: any) => {
              const on = agents.includes(u.id);
              return (
                <div key={u.id} className="flex items-center gap-2 text-sm">
                  <label className="flex min-w-0 flex-1 items-center gap-2">
                    <input type="checkbox" className="accent-[var(--brand)]" checked={on} onChange={(e) => setAgents(e.target.checked ? [...agents, u.id] : agents.filter((a) => a !== u.id))} />
                    <span className="truncate">{u.name}</span>
                  </label>
                  {share === 'all' && (
                    <input type="number" min="0" inputMode="numeric" aria-label={`How many numbers for ${u.name}`} placeholder="Equal share" disabled={!on}
                      className="h-8 w-28 rounded-lg border border-line bg-surface px-2 text-right text-sm tabular-nums disabled:opacity-40"
                      value={counts[u.id] ?? ''} onChange={(e) => setCounts({ ...counts, [u.id]: e.target.value })} />
                  )}
                </div>
              );
            })}
          </div>
          {!!rows.length && !!agents.length && (
            <p className="mt-2 text-xs text-muted">{share === 'rolling'
              ? `${Math.min(rows.length, agents.length * (rolling?.batch_size ?? 0))} numbers shared out now, the rest wait in the list and go out as people work.`
              : typed ? `${Math.min(typed, rows.length)} by count, about ${Math.max(0, rows.length - typed)} shared equally (before repeats and invalid numbers are removed).` : `About ${Math.ceil(rows.length / agents.length)} each.`}</p>
          )}
        </fieldset>
        <TextField label="WhatsApp consent source (optional)" hint="Fill this in only if these people agreed to WhatsApp messages." value={f.consent} onChange={(e) => setF({ ...f, consent: e.target.value })} />
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" busy={busy} disabled={!rows.length || !agents.length || f.name.trim().length < 2 || !rollingOk} onClick={submit}>Create list</Button>
        </div>
      </div>
    </Modal>
  );
}

/** Admin only. Keeps every number as a lead, or moves the uncalled ones to Deleted leads, where they can be restored. */
function DeleteListModal({ list, onClose }: { list: any; onClose: () => void }) {
  const { data } = useApi(`/erase/call-lists/${list.id}`);
  const [mode, setMode] = useState<'keep' | 'move_uncalled'>('keep');
  const { busy, run } = useAction();
  const go = async () => { if (await run(() => api.post(`/erase/call-lists/${list.id}`, { mode }), 'List deleted')) onClose(); };
  return (
    <Modal title={`Delete list: ${list.name}`} onClose={onClose}>
      {!data ? <InlineLoader label="Loading list" /> : (
        <div className="space-y-3 text-sm">
          <p className="text-ink">{data.numbers} numbers, {data.uncalled} not called yet.</p>
          <label className="flex items-start gap-2"><input type="radio" name="mode" className="mt-1 accent-[var(--brand)]" checked={mode === 'keep'} onChange={() => setMode('keep')} />
            <span><b className="text-ink">Keep all numbers as leads.</b> Only the list goes.</span></label>
          <label className="flex items-start gap-2"><input type="radio" name="mode" className="mt-1 accent-[var(--brand)]" checked={mode === 'move_uncalled'} onChange={() => setMode('move_uncalled')} />
            <span><b className="text-ink">Also move the {data.uncalled} uncalled numbers to Deleted leads.</b> They can be restored from Settings, Deleted leads. Called numbers stay.</span></label>
          <Notice>Deleting the list cannot be undone. It is written to the audit log.</Notice>
          <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="danger" busy={busy} onClick={go}>Delete list</Button></div>
        </div>
      )}
    </Modal>
  );
}

/** Who is on a list, what each holds (untouched, worked), and how numbers go out: rolling top-ups, pause, idle hand-over. */
function SharingModal({ list, onClose }: { list: any; onClose: () => void }) {
  const { data, error, reload } = useApi(`/dialer/lists/${list.id}/setup`);
  const { data: people } = useApi('/directory');
  const [form, setForm] = useState<any>(null);
  const [adding, setAdding] = useState('');
  const { busy, run } = useAction();
  useEffect(() => {
    if (data && !form) setForm({ rolling: data.list.rolling, paused: data.list.paused, idle: String(data.list.idle_hours),
      batch: String(data.list.batch_size), below: String(data.list.refill_below), refill: String(data.list.refill_size) });
  }, [data]);
  const members = data?.members ?? [];
  const callers = (people?.users ?? []).filter((u: any) => isLeadRole(u.role) && (!people?.team_ids || people.team_ids.includes(u.id)) && !members.some((m: any) => m.id === u.id));
  const rows = data?.rows ?? {};
  const send = async (body: Record<string, unknown>, done: string) => {
    const r = await run(() => api.patch(`/dialer/lists/${list.id}`, body), done);
    if (r) void reload();
    return r;
  };
  const save = () => send({
    rolling: form.rolling ? { batch_size: Number(form.batch) || 1, refill_below: Math.max(1, Number(form.below) || 1), refill_size: Number(form.refill) || 1 } : null,
    paused: form.paused, idle_hours: Number(form.idle),
  }, 'Saved');
  // Adding or taking off a person sends only that change, never unsaved settings.
  const toggleMember = (id: number, active: boolean) => send({ members: [{ user_id: id, active }] }, active ? 'Added to the list' : 'Taken off the list; their untouched numbers move to the others');

  return (
    <Modal title={`Sharing: ${list.name}`} onClose={onClose} wide>
      {error ? <ErrorNote>{error}</ErrorNote> : !data || !form ? <InlineLoader label="Loading list" /> : (
        <div className="space-y-4">
          <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
            {[
              ['Shared out', rows.assigned ?? 0], ['Waiting', rows.waiting ?? 0], ['Already in CRM', rows.existing ?? 0], ['Rejected', (rows.invalid ?? 0) + (rows.repeat ?? 0)],
            ].map(([label, n]) => (
              <div key={label as string} className="rounded-xl border border-line px-3 py-2"><p className="text-xs text-muted">{label}</p><p className="num text-lg font-semibold text-ink">{n as number}</p></div>
            ))}
          </div>
          {(rows.invalid || rows.repeat || rows.existing) ? (
            <a className="inline-flex items-center gap-1.5 text-sm font-medium text-brand-ink underline" href={`/api/dialer/lists/${list.id}/rejected.csv`}><Download size={15} />Download rows not added, with the reason</a>
          ) : null}

          <fieldset className="space-y-2 text-sm">
            <legend className="mb-1 text-[13px] font-medium">How numbers go out</legend>
            <label className="flex items-center gap-2"><input type="checkbox" className="accent-[var(--brand)]" checked={form.rolling} onChange={(e) => setForm({ ...form, rolling: e.target.checked })} />Rolling top-ups</label>
            {!form.rolling && data.list.rolling && (rows.waiting ?? 0) > 0 && (
              <Notice>{form.paused
                ? `The list is paused, so its ${rows.waiting} waiting numbers stay waiting. Un-pausing shares them out.`
                : `Saving with Rolling off shares the ${rows.waiting} waiting numbers out now, equally among the people on this list.`}</Notice>
            )}
            {form.rolling && (
              <div className="ml-6 flex flex-wrap items-center gap-2 text-muted">
                Top up <input type="number" min="1" aria-label="Numbers added in each top-up" className={numberBox} value={form.refill} onChange={(e) => setForm({ ...form, refill: e.target.value })} />
                when someone has fewer than <input type="number" min="1" aria-label="Top up when untouched numbers fall below" className={numberBox} value={form.below} onChange={(e) => setForm({ ...form, below: e.target.value })} /> untouched.
              </div>
            )}
            <label className="flex items-center gap-2"><input type="checkbox" className="accent-[var(--brand)]" checked={form.paused} onChange={(e) => setForm({ ...form, paused: e.target.checked })} />Pause top-ups (numbers already given out stay)</label>
            <label className="flex flex-wrap items-center gap-2">
              <span>If someone stops working the list</span>
              <Select aria-label="Move untouched numbers when someone is idle" value={form.idle} onChange={(e) => setForm({ ...form, idle: e.target.value })} className="w-auto">
                <option value="0">Move only when switched off or taken off</option>
                <option value="2">Also after 2 idle office hours</option>
                <option value="4">Also after 4 idle office hours</option>
                <option value="8">Also after a full idle office day</option>
              </Select>
            </label>
            <div className="flex justify-end"><Button variant="primary" size="sm" busy={busy} onClick={() => save()}>Save settings</Button></div>
          </fieldset>

          <fieldset>
            <legend className="mb-1 text-[13px] font-medium">People on this list</legend>
            <p className="mb-2 text-xs text-muted">Untouched: given out but not called yet. Taking someone off moves their untouched numbers to the others; numbers they already called stay with them.</p>
            <ul className="divide-y divide-line rounded-xl border border-line text-sm">
              {members.map((m: any) => (
                <li key={m.id} className="flex flex-wrap items-center gap-2 px-3 py-2">
                  <span className={cx('min-w-0 flex-1 truncate', !m.active && 'text-muted line-through')}>{m.name}</span>
                  {m.account !== 'active' && <Badge tone="amber">Switched off</Badge>}
                  <span className="text-xs text-muted tabular-nums">{m.untouched} untouched · {m.worked} worked{m.last_seen ? ` · seen ${timeAgo(m.last_seen)}` : ''}</span>
                  <Button size="sm" busy={busy} onClick={() => toggleMember(m.id, !m.active)}>{m.active ? 'Take off' : 'Put back'}</Button>
                </li>
              ))}
            </ul>
            {!!callers.length && (
              <div className="mt-2 flex gap-2">
                <Select aria-label="Add a person to this list" value={adding} onChange={(e) => setAdding(e.target.value)}>
                  <option value="">Add a person…</option>
                  {callers.map((u: any) => <option key={u.id} value={u.id}>{u.name}</option>)}
                </Select>
                <Button disabled={!adding} busy={busy} onClick={async () => { if (await toggleMember(Number(adding), true)) setAdding(''); }}>Add</Button>
              </div>
            )}
          </fieldset>
        </div>
      )}
    </Modal>
  );
}

function ResplitModal({ list, onClose }: { list: any; onClose: () => void }) {
  const { data } = useApi(`/dialer/lists/${list.id}/people`);
  const { data: people } = useApi('/directory');
  const [from, setFrom] = useState<number[]>([]);
  const [to, setTo] = useState<number[]>([]);
  const [mode, setMode] = useState<'equal' | 'count'>('equal');
  const [counts, setCounts] = useState<Record<number, string>>({});
  const [result, setResult] = useState<any>(null);
  const { busy, run } = useAction();
  const holders = data?.people ?? [];
  // Same rule as reassigning leads: a manager with a team moves numbers only within it.
  const callers = (people?.users ?? []).filter((u: any) => isLeadRole(u.role) && (!people?.team_ids || people.team_ids.includes(u.id)));
  const available = holders.filter((p: any) => from.includes(p.id)).reduce((s: number, p: any) => s + p.uncalled, 0);
  const toggle = (set: number[], id: number, fn: (v: number[]) => void) => fn(set.includes(id) ? set.filter((x) => x !== id) : [...set, id]);
  const submit = async () => {
    const r = await run(() => api.post(`/dialer/lists/${list.id}/resplit`, {
      from_ids: from, to_ids: to, mode,
      counts: mode === 'count' ? Object.fromEntries(to.map((id) => [id, Number(counts[id]) || 0])) : undefined,
    }));
    if (r) setResult(r);
  };
  if (result) {
    return (
      <Modal title="Numbers moved" onClose={onClose}>
        <p className="text-sm text-ink"><b>{result.moved}</b> uncalled numbers moved.{result.left ? ` ${result.left} stayed where they were.` : ''} Each person has been told once.</p>
        <div className="mt-3 flex justify-end"><Button variant="primary" onClick={onClose}>Done</Button></div>
      </Modal>
    );
  }
  return (
    <Modal title={`Re-split: ${list.name}`} onClose={onClose} wide>
      {!data ? <InlineLoader label="Loading people" /> : (
        <div className="space-y-4">
          <p className="text-[13px] text-muted">Only numbers nobody has called yet are moved. Numbers already called stay with their caller.</p>
          <fieldset>
            <legend className="mb-1 text-[13px] font-medium">Take uncalled numbers from</legend>
            <ul className="divide-y divide-line rounded-xl border border-line">
              {holders.map((p: any) => (
                <li key={p.id}>
                  <label className="flex items-center gap-2 px-3 py-2 text-sm">
                    <input type="checkbox" className="accent-[var(--brand)]" checked={from.includes(p.id)} disabled={!p.uncalled} onChange={() => toggle(from, p.id, setFrom)} />
                    <span className="flex-1">{p.name}</span>
                    <span className="text-xs text-muted tabular-nums">{p.uncalled} uncalled of {p.total}</span>
                  </label>
                </li>
              ))}
            </ul>
          </fieldset>
          <fieldset>
            <legend className="mb-1 text-[13px] font-medium">Give them to</legend>
            <div className="mb-2 flex gap-4 text-sm">
              <label className="flex items-center gap-1.5"><input type="radio" name="mode" className="accent-[var(--brand)]" checked={mode === 'equal'} onChange={() => setMode('equal')} />Share equally</label>
              <label className="flex items-center gap-1.5"><input type="radio" name="mode" className="accent-[var(--brand)]" checked={mode === 'count'} onChange={() => setMode('count')} />By count</label>
            </div>
            <div className="scroll-thin max-h-56 space-y-1 overflow-y-auto">
              {callers.map((u: any) => (
                <div key={u.id} className="flex items-center gap-2 text-sm">
                  <label className="flex min-w-0 flex-1 items-center gap-2">
                    <input type="checkbox" className="accent-[var(--brand)]" checked={to.includes(u.id)} onChange={() => toggle(to, u.id, setTo)} />
                    <span className="truncate">{u.name}</span>
                  </label>
                  {mode === 'count' && (
                    <input type="number" min="0" inputMode="numeric" aria-label={`How many for ${u.name}`} disabled={!to.includes(u.id)}
                      className="h-8 w-24 rounded-lg border border-line bg-surface px-2 text-right text-sm tabular-nums disabled:opacity-40"
                      value={counts[u.id] ?? ''} onChange={(e) => setCounts({ ...counts, [u.id]: e.target.value })} />
                  )}
                </div>
              ))}
            </div>
          </fieldset>
          <p className="text-sm text-ink">{available} uncalled number{available === 1 ? '' : 's'} selected{mode === 'equal' && to.length ? `, about ${Math.ceil(available / to.length)} each` : ''}.</p>
          <div className="flex justify-end gap-2">
            <Button onClick={onClose}>Cancel</Button>
            <Button variant="primary" busy={busy} disabled={!from.length || !to.length || !available} onClick={submit}>Move numbers</Button>
          </div>
        </div>
      )}
    </Modal>
  );
}

const at = (daysAhead: number, hour: number) => { const d = new Date(Date.now() + daysAhead * 86400000); d.setHours(hour, 0, 0, 0); return d; };
const FOLLOW_UPS = [
  { label: 'In 1 hour', at: () => new Date(Date.now() + 3600000) },
  { label: 'In 2 hours', at: () => new Date(Date.now() + 2 * 3600000) },
  { label: 'This evening 6 pm', at: () => at(0, 18), hide: () => new Date().getHours() >= 17 },
  { label: 'Tomorrow 11 am', at: () => at(1, 11) },
  { label: 'In 3 days', at: () => at(3, 11) },
  { label: 'Next week', at: () => at(7, 11) },
];
/** What the follow-up is for, chosen with a custom date and time. */
const FOLLOW_UP_TYPES = ['Call back', 'WhatsApp', 'Meeting', 'Site visit reminder', 'Send documents'];
/** "2026-11-16T14:30" for a datetime-local box, in the phone's own time. */
const localInput = (d: Date) => new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
/** Each call result gets a colour and an icon, so the choice is quick to see. */
const OUTCOME: Record<string, { tone: Accent; icon: ReactNode }> = {
  Connected: { tone: 'ok', icon: <PhoneCall size={15} /> },
  Interested: { tone: 'ok', icon: <ThumbsUp size={15} /> },
  Qualified: { tone: 'gold', icon: <Flame size={15} /> },
  'Call Back': { tone: 'info', icon: <Clock size={15} /> },
  Tentative: { tone: 'info', icon: <Clock size={15} /> },
  Busy: { tone: 'warn', icon: <PhoneMissed size={15} /> },
  'Not Reachable': { tone: 'warn', icon: <PhoneMissed size={15} /> },
  'Low Budget': { tone: 'violet', icon: <Wallet size={15} /> },
  Broker: { tone: 'violet', icon: <UserRoundX size={15} /> },
  'Not To Pitch': { tone: 'muted', icon: <Ban size={15} /> },
  'Not Interested': { tone: 'danger', icon: <ThumbsDown size={15} /> },
  'Wrong Number': { tone: 'danger', icon: <Ban size={15} /> },
};
/** Results that mean the customer must be called again, so a follow-up is required. */
const NEEDS_FOLLOW_UP = ['Call Back', 'Busy', 'Tentative'];

function Session({ list, onExit }: { list: number | null; onExit: () => void }) {
  const [skip, setSkip] = useState(0);
  const { data, error, loading, reload } = useApi(`/dialer/next?${list ? `list=${list}&` : ''}${skip ? `skip=${skip}` : ''}`);
  const [calling, setCalling] = useState(false);
  const [outcome, setOutcome] = useState('');
  const [notes, setNotes] = useState('');
  const [followUp, setFollowUp] = useState(-1); // -1 none, -2 custom date and time, otherwise a quick choice
  const [custom, setCustom] = useState({ when: '', type: 'Call back' });
  const [script, setScript] = useState(false);
  const { busy, run } = useAction();
  const { busy: checking, callLead } = useCallCheck();

  // A reopened app must finish the open call before anything else.
  useEffect(() => { if (data?.pending) setCalling(true); }, [data?.pending, data?.lead?.id]);

  // On a computer, keys 1 to 9 pick the first nine results. They do nothing while typing or while a window is open.
  useEffect(() => {
    if (!calling) return;
    const pick = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey || e.altKey || !/^[1-9]$/.test(e.key)) return;
      if (!window.matchMedia('(min-width: 768px)').matches) return;
      const el = document.activeElement as HTMLElement | null;
      if (el && (/^(INPUT|TEXTAREA|SELECT)$/.test(el.tagName) || el.isContentEditable)) return;
      if (document.querySelector('[role="dialog"]')) return;
      const choice = DISPOSITIONS[Number(e.key) - 1];
      if (choice) setOutcome(choice);
    };
    window.addEventListener('keydown', pick);
    return () => window.removeEventListener('keydown', pick);
  }, [calling]);

  if (loading) return <Spinner />;
  if (error) return <ErrorNote>{error}</ErrorNote>;
  const lead = data?.lead;
  if (!lead) {
    return (
      <Card tone="ok" className="mx-auto max-w-lg">
        <div className="page-in flex flex-col items-center px-4 pt-8 text-center">
          <SuccessTick size={64} />
          <p className="mt-3 text-lg font-semibold text-ink">Your queue is clear</p>
          <p className="mt-1 text-muted">{data?.calls_today ?? 0} calls made today. Nice work.</p>
        </div>
        <div className="pt-4 pb-6 text-center"><Button variant="primary" onClick={onExit}>Back to lists</Button></div>
      </Card>
    );
  }

  // Calling lists already give each number to one person, so this warns only if someone else called in the last 30 minutes.
  const call = async () => {
    if (await callLead(lead.id, () => placeCall(lead.id, lead.phone), { dialer: true })) setCalling(true);
  };
  const sessionTotal = data.calls_today + data.remaining;
  const touch = (channel: string) => run(() => api.post(`/leads/${lead.id}/touch`, { channel }));
  const dueDate = followUp === -2 ? (custom.when ? new Date(custom.when) : null) : followUp >= 0 ? FOLLOW_UPS[followUp].at() : null;
  const followUpProblem =
    followUp === -2 && !custom.when ? 'Choose the date and time.'
    : dueDate && dueDate.getTime() < Date.now() - 60000 ? 'That time has already passed.'
    : !dueDate && NEEDS_FOLLOW_UP.includes(outcome) ? `"${outcome}" needs a follow-up. Pick when to call again.`
    : '';
  const save = async () => {
    const connected = ['Connected', 'Qualified', 'Call Back', 'Not Interested'].includes(outcome);
    const seconds = callSeconds();
    const ok = await run(async () => {
      await api.post(`/leads/${lead.id}/call`, { disposition: outcome, notes, duration_seconds: connected ? seconds : undefined });
      if (dueDate) {
        await api.post(`/leads/${lead.id}/tasks`, { type: followUp === -2 ? custom.type : 'Call back', due_at: localToUtc(dueDate.toISOString()), notes });
      }
      return true;
    });
    if (ok) {
      setCalling(false); setOutcome(''); setNotes(''); setFollowUp(-1); setCustom({ when: '', type: 'Call back' }); setScript(false); setSkip(0);
      void reload();
    }
  };

  return (
    <div className="mx-auto max-w-lg">
      <div className="mb-3 flex items-center justify-between gap-2">
        <Button size="sm" variant="ghost" disabled={calling} onClick={onExit}><ArrowLeft size={15} />Lists</Button>
        <div className="flex items-center gap-3 rounded-2xl border border-line bg-surface px-3 py-1.5" role="status">
          <Ring size={44} value={sessionTotal ? (data.calls_today / sessionTotal) * 100 : 0} label="Calls done today out of today's total" tone="brand" />
          <span className="text-[13px] leading-tight text-muted"><b className="num block text-[15px] text-ink">{data.calls_today} calls today</b>{data.remaining} left in the queue</span>
        </div>
      </div>
      <div key={lead.id} className="page-in">
      <Card tone="brand" className="p-4">
        <div className="flex items-start justify-between gap-2">
          <div className="flex min-w-0 items-center gap-3">
            <IconChip icon={<Phone size={18} />} tone="brand" solid />
            <div className="min-w-0">
              {data.why && <span className={cx('mb-0.5 inline-block rounded-full px-2 py-0.5 text-[11px] font-semibold', data.why === 'Fresh enquiry' || data.why === 'Hot lead' ? 'bg-danger-soft text-danger-ink' : 'bg-surface-2 text-muted')}>{data.why}</span>}
              <Link to={`/leads/${lead.id}`} className="block truncate text-xl font-bold text-ink hover:text-brand-ink">{lead.name}</Link>
              <p className="text-muted tabular-nums">{prettyPhone(lead.phone)}</p>
            </div>
          </div>
          <TempBadge value={lead.temperature} score={lead.score} />
        </div>
        <p className="mt-2 text-sm">{[data.project?.name, lead.configuration, lead.budget_lakhs ? lakhs(lead.budget_lakhs) : '', lead.source].filter(Boolean).join(' · ')}</p>
        <div className="mt-1 flex flex-wrap gap-1.5"><Badge>{lead.stage}</Badge>{lead.intent && lead.intent !== 'general' && <Badge tone="brand">Asked about {lead.intent}</Badge>}</div>
        {data.last && <p className="mt-2 rounded-lg bg-surface-2 px-3 py-2 text-[13px]"><b className="text-ink">{timeAgo(data.last.created_at)} ago:</b> {data.last.title}{data.last.body ? `. ${data.last.body}` : ''}</p>}
        {(data.project?.call_script || data.project?.objections) && (
          <button className="mt-2 text-sm text-brand-ink underline" onClick={() => setScript(!script)}>{script ? 'Hide script' : 'Show call script'}</button>
        )}
        {script && <p className="mt-1 text-sm whitespace-pre-line">{data.project.call_script}{data.project.objections ? `\n\n${data.project.objections}` : ''}</p>}

        {!calling ? (
          <>
            <Button variant="primary" className="mt-4 h-12 w-full text-base" busy={checking} disabled={lead.phone_masked} onClick={call}><Phone size={18} />Call now</Button>
            {lead.phone_masked && <p className="mt-1.5 text-center text-[13px] text-muted">Call is off because this number is hidden for you.</p>}
            <div className="mt-2 grid grid-cols-3 gap-2">
              <Link to={`/inbox/${lead.id}`}><Button variant="whatsapp" className="w-full"><MessageCircle size={16} />Chat</Button></Link>
              <a href={smsLink(lead.phone, lead.name)} onClick={() => touch('sms')}><Button className="w-full"><MessageSquareText size={16} />SMS</Button></a>
              {lead.email
                ? <a href={emailLink(lead.email)} onClick={() => touch('email')}><Button className="w-full"><Mail size={16} />Email</Button></a>
                : <Button disabled><Mail size={16} />Email</Button>}
            </div>
            <Button variant="ghost" className="mt-2 w-full" onClick={() => setSkip(lead.id)}><PhoneForwarded size={15} />Skip for now</Button>
          </>
        ) : (
          <div className="mt-4 border-t border-line pt-3">
            <Notice>Save the result of this call to move to the next lead.</Notice>
            <div className="mt-3 grid grid-cols-2 gap-2">
              {DISPOSITIONS.map((d, i) => {
                const look = OUTCOME[d] ?? { tone: 'muted' as Accent, icon: null };
                return (
                  <Button key={d} variant={d === outcome ? 'primary' : 'secondary'} aria-pressed={d === outcome} onClick={() => setOutcome(d)} className="justify-start max-sm:min-h-11">
                    <span className={cx('tone-' + look.tone, 'grid size-6 shrink-0 place-items-center rounded-lg', d === outcome ? 'bg-white/25 text-current' : 'bg-[var(--t-soft)] text-[var(--t-ink)]')} aria-hidden="true">{look.icon}</span>
                    <span className="min-w-0 flex-1 truncate text-left">{d}</span>
                    {i < 9 && <kbd className="max-md:hidden rounded border border-current/20 px-1 text-[10px] font-semibold opacity-60" aria-hidden="true">{i + 1}</kbd>}
                  </Button>
                );
              })}
            </div>
            <Textarea aria-label="Call notes" className="mt-2" rows={2} placeholder="Notes" value={notes} onChange={(e) => setNotes(e.target.value)} />
            <p className="mt-2 mb-1 text-[13px] font-medium">Follow up</p>
            <div className="flex flex-wrap gap-1.5">
              {FOLLOW_UPS.map((o, i) => (o.hide?.() ? null : (
                <button key={o.label} aria-pressed={followUp === i} onClick={() => setFollowUp(followUp === i ? -1 : i)}
                  className={cx('rounded-full border px-2.5 py-1 text-[13px]', followUp === i ? 'border-brand bg-brand-soft font-medium text-brand-ink' : 'border-line')}>{o.label}</button>
              )))}
              <button aria-pressed={followUp === -2} onClick={() => setFollowUp(followUp === -2 ? -1 : -2)}
                className={cx('inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-[13px]', followUp === -2 ? 'border-brand bg-brand-soft font-medium text-brand-ink' : 'border-line')}><CalendarClock size={13} />Pick date & time</button>
            </div>
            {followUp === -2 && (
              <div className="mt-2 grid grid-cols-[1fr_auto] gap-2">
                <Input type="datetime-local" aria-label="Follow-up date and time" min={localInput(new Date())} value={custom.when} onChange={(e) => setCustom({ ...custom, when: e.target.value })} />
                <Select aria-label="Follow-up type" value={custom.type} onChange={(e) => setCustom({ ...custom, type: e.target.value })}>
                  {FOLLOW_UP_TYPES.map((t) => <option key={t}>{t}</option>)}
                </Select>
              </div>
            )}
            {dueDate && !followUpProblem && <p className="mt-1.5 text-[13px] text-muted">Follow-up: {dueDate.toLocaleString('en-IN', { weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' })}</p>}
            {outcome && followUpProblem && <p className="mt-1.5 text-[13px] text-red-700 dark:text-red-300">{followUpProblem}</p>}
            <Button variant="primary" className="mt-3 h-11 w-full" busy={busy} disabled={!outcome || Boolean(followUpProblem)} onClick={save}>Save and next lead</Button>
          </div>
        )}
      </Card>
      </div>
    </div>
  );
}

export default function Dialer() {
  const { can } = useAuth();
  const { data, error, loading, reload } = useApi('/dialer/lists', ['leads']);
  const [params, setParams] = useSearchParams();
  // /dial?start=1 opens the session on the first render (with list=<id> for one list). The keys are then removed from the address.
  const [active, setActive] = useState<{ list: number | null } | null>(() => (params.get('start') === '1' ? { list: Number(params.get('list')) || null } : null));
  useEffect(() => {
    if (!params.has('start') && !params.has('list')) return;
    setParams((cur) => { const next = new URLSearchParams(cur); next.delete('start'); next.delete('list'); return next; }, { replace: true });
  }, []);
  const [creating, setCreating] = useState(false);
  const [resplitting, setResplitting] = useState<any>(null);
  const [sharing, setSharing] = useState<any>(null);
  const [deleting, setDeleting] = useState<any>(null);
  const { user } = useAuth();
  const { f, set, clear, activeCount } = useFilters(['q', 'project', 'progress', 'sort'] as const);
  if (active) return <Page><Session list={active.list} onExit={() => { setActive(null); void reload(); }} /></Page>;
  const lists = filterRows<any>(data?.lists, f, {
    search: (l) => [l.name, l.project_name],
    match: { project: (l) => l.project_name },
    test: (l) => !f.progress || (f.progress === 'done' ? l.untouched === 0 : l.untouched > 0),
    sort: { left: (a, b) => b.untouched - a.untouched, interested: (a, b) => b.interested - a.interested },
  });
  return (
    <Page>
      <PageHeader band icon={<Phone size={22} />} tone="ok" title="Calling" subtitle="One lead at a time, with every result saved"
        actions={<>
          {can('lead.import') && <Button onClick={() => setCreating(true)}><Upload size={16} />New list</Button>}
          <Button variant="primary" onClick={() => setActive({ list: null })}><Phone size={16} />Start calling</Button>
        </>} />
      {error && <ErrorNote>{error}</ErrorNote>}
      {loading && !data && <Spinner />}
      {data && !data.lists.length && <Card><Empty art="phone" title="No calling lists yet">Start calling works through your assigned leads. Create a list to work a cold-calling file.</Empty></Card>}
      {!!data?.lists.length && (
        <FilterBar search={<SearchBox placeholder="Search lists" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={clear} shown={lists.length} total={data.lists.length} noun="lists">
          <FilterPill label="Project" value={f.project} options={optionsFrom<any>(data.lists, (l) => l.project_name)} onChange={(project) => set({ project })} />
          <FilterPill label="Progress" value={f.progress} options={[{ value: 'open', label: 'Calls remaining' }, { value: 'done', label: 'Finished' }]} onChange={(progress) => set({ progress })} />
          <FilterPill label="Sort" value={f.sort} options={[{ value: '', label: 'Newest first' }, { value: 'left', label: 'Most calls left' }, { value: 'interested', label: 'Most interested' }]} onChange={(sort) => set({ sort })} clearable={false} />
        </FilterBar>
      )}
      <div className="grid gap-3 md:grid-cols-2">
        {lists.map((l: any) => {
          const worked = l.total - l.untouched;
          const all = l.total + (l.waiting ?? 0); // numbers still waiting in a rolling list count too
          const percent = all ? Math.round((worked / all) * 100) : 0;
          const finished = l.total > 0 && l.untouched === 0 && !l.waiting;
          return (
          <CardLink key={l.id} onOpen={() => setActive({ list: l.id })} label={`Open calling list ${l.name}`} className={cx('card-accent p-4 pr-6', toneClass(finished ? 'ok' : 'brand'))}>
            <div className="flex items-start justify-between gap-2">
              <button type="button" onClick={() => setActive({ list: l.id })} className="min-w-0 text-left font-semibold text-ink hover:text-brand-ink hover:underline">{l.name}</button>
              <div className="flex shrink-0 flex-wrap justify-end gap-1">
                {l.kind && l.kind !== 'Database' && <Badge tone="violet">{l.kind === 'CP' ? 'CP list' : l.kind}</Badge>}
                {!!l.rolling && <Badge tone={l.paused ? 'amber' : 'info'}>{l.paused ? 'Paused' : 'Rolling'}</Badge>}
                {finished && <Badge tone="green">Finished</Badge>}
              </div>
            </div>
            <p className="text-[13px] text-muted">{l.project_name ?? 'No project'} · {all} contacts{l.waiting ? ` · ${l.waiting} waiting to go out` : ''}</p>
            <div className="mt-2 flex items-center gap-2">
              <div className="min-w-0 flex-1"><Progress value={percent} tone={finished ? 'ok' : 'brand'} label={`${l.name}: ${percent} percent worked`} /></div>
              <span className="num w-10 text-right text-[13px] font-semibold text-ink">{percent}%</span>
            </div>
            <p className="mt-1 text-[13px]">{worked} worked · {l.interested} interested</p>
            <div className="mt-2 flex flex-wrap gap-2">
              <Button size="sm" onClick={() => setActive({ list: l.id })}><Phone size={14} />Call this list</Button>
              {can('lead.reassign') && <Button size="sm" onClick={() => setSharing(l)}><Users size={14} />Sharing</Button>}
              {can('lead.reassign') && <Button size="sm" onClick={() => setResplitting(l)}><Shuffle size={14} />Re-split</Button>}
              {user!.role === 'admin' && <EraseButton label="Delete list" onClick={() => setDeleting(l)} />}
            </div>
          </CardLink>
          );
        })}
      </div>
      {creating && <NewListModal onClose={() => { setCreating(false); void reload(); }} />}
      {resplitting && <ResplitModal list={resplitting} onClose={() => { setResplitting(null); void reload(); }} />}
      {sharing && <SharingModal list={sharing} onClose={() => { setSharing(null); void reload(); }} />}
      {deleting && <DeleteListModal list={deleting} onClose={() => { setDeleting(null); void reload(); }} />}
    </Page>
  );
}
