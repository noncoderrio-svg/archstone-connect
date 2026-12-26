import { Users } from 'lucide-react';
import { useEffect, useState } from 'react';
import { api, useApi } from '../../lib/api.ts';
import { Button, Card, CardHeader, ErrorNote, Switch, TextField, useAction } from '../ui.tsx';
import type { SharedRules } from './types.ts';

const FIELDS = [
  { key: 'max_people', label: 'Most people on one lead', min: 2, max: 20, hint: '2 to 20.' },
  { key: 'gap_minutes', label: 'Minutes between callers', min: 0, max: 1440, hint: 'The calling queue waits this long.' },
  { key: 'daily_limit', label: 'Calls a day to one customer', min: 0, max: 20, hint: '0 means no limit.' },
] as const;
type Draft = Record<(typeof FIELDS)[number]['key'], string> & { enabled: boolean };
const toDraft = (s: SharedRules): Draft => ({ enabled: s.enabled, max_people: String(s.max_people), gap_minutes: String(s.gap_minutes), daily_limit: String(s.daily_limit) });

/** The switch and limits for giving one lead to several people. Administrators only: the server shows it to nobody else. */
export default function SharedSettings() {
  const { data, error, reload } = useApi<{ settings: SharedRules }>('/shared-leads/settings');
  const [f, setF] = useState<Draft | null>(null);
  const { busy, run } = useAction();
  useEffect(() => { if (data) setF(toDraft(data.settings)); }, [data]);
  if (error && !data) return <ErrorNote onRetry={reload}>{error}</ErrorNote>;
  if (!data || !f) return null;
  const good = FIELDS.every((x) => /^\d+$/.test(f[x.key].trim()) && Number(f[x.key]) >= x.min && Number(f[x.key]) <= x.max);
  const changed = JSON.stringify(f) !== JSON.stringify(toDraft(data.settings));
  const save = async () => {
    const body = { enabled: f.enabled, ...Object.fromEntries(FIELDS.map((x) => [x.key, Number(f[x.key])])) };
    if (await run(() => api.put('/shared-leads/settings', body), 'Shared leads saved')) await reload();
  };
  return (
    <Card>
      <CardHeader tone="muted" icon={<Users size={16} />} title="Shared leads" hint="Only administrators see this" />
      <div className="flex items-start gap-3 border-t border-line px-4 py-3">
        <span className="min-w-0 flex-1">
          <span className="block text-sm font-medium text-ink">Give one lead to several people</span>
          <span className="block text-[13px] text-muted">Each person works on their own project and sees only their own work. They are never told about each other. You see everything.</span>
          {!f.enabled && data.settings.enabled && <span className="mt-1 block text-[13px] font-medium text-warn-ink">Nothing new can be shared. Leads already shared stay private and keep working.</span>}
        </span>
        <span className="flex shrink-0 items-center gap-2 pt-0.5">
          <span className="w-7 text-right text-xs font-medium text-muted">{f.enabled ? 'On' : 'Off'}</span>
          <Switch checked={f.enabled} label={`Shared leads: ${f.enabled ? 'on' : 'off'}`} onChange={(enabled) => setF({ ...f, enabled })} />
        </span>
      </div>
      <div className="grid gap-3 border-t border-line px-4 py-3 sm:grid-cols-3">
        {FIELDS.map((x) => (
          <TextField key={x.key} label={x.label} hint={x.hint} type="number" inputMode="numeric" min={x.min} max={x.max} value={f[x.key]} onChange={(e) => setF({ ...f, [x.key]: e.target.value })} />
        ))}
      </div>
      <p className="px-4 pb-3 text-[13px] text-muted">The wait and the daily limit only change the order of the calling queue. Nobody is stopped from calling and callers see no message.</p>
      {changed && (
        <div className="flex flex-wrap items-center gap-2 border-t border-line px-4 py-3">
          <Button variant="primary" busy={busy} disabled={!good} onClick={save}>Save shared leads</Button>
          <Button variant="ghost" onClick={() => setF(toDraft(data.settings))}>Undo changes</Button>
          {!good && <span className="text-[13px] text-danger-ink">Check the numbers.</span>}
        </div>
      )}
    </Card>
  );
}
