import { Flame, Gauge, Sparkles } from 'lucide-react';
import { useState } from 'react';
import { api, useApi } from '../lib/api.ts';
import { ago } from '../lib/format.ts';
import { whoBody, type Who } from './shared/types.ts';
import { Badge, Button, Card, CardHeader, Modal, Select, Spinner, TempBadge, TextField, cx, useAction } from './ui.tsx';

/**
 * Why this lead has its score: the points now (each with its reason), who set the temperature, AI suggestions
 * waiting for a person, and the history of every change with its source and time.
 * `ask` first finds out whose temperature it is; null means the person changed their mind.
 */
export function ScoreCard({ leadId, canEdit, ask }: { leadId: number; canEdit: boolean; ask?: () => Promise<Who | null> }) {
  const { data, reload } = useApi(`/leads/${leadId}/score`, ['leads']);
  const [setting, setSetting] = useState<Who | null>(null);
  const [history, setHistory] = useState(false);
  const { busy, run } = useAction();
  if (!data) return <Card className="p-4"><Spinner /></Card>;
  const decide = async (id: number, decision: 'accept' | 'dismiss') => {
    if (await run(() => api.post(`/suggestions/${id}/${decision}`, {}), decision === 'accept' ? 'Temperature confirmed' : 'Suggestion dismissed')) void reload();
  };
  const automatic = async () => {
    const who = ask ? await ask() : {};
    if (who && await run(() => api.post(`/leads/${leadId}/temperature`, { temperature: null, ...whoBody(who) }), 'Temperature follows the score again')) void reload();
  };

  return (
    <Card tone="gold">
      <CardHeader tone="gold" icon={<Gauge size={16} />} title={`Score ${data.score}`}
        hint={`Hot from ${data.lines.hot}, Warm from ${data.lines.warm}. Every point below has a reason.`}
        action={<TempBadge value={data.temperature} score={data.score} />} />
      <div className="space-y-3 px-4 pb-4">
        {data.suggestions.map((s: any) => (
          <div key={s.id} className="rounded-xl border border-violet-300/50 bg-violet-50/60 p-3 text-sm dark:bg-violet-950/20">
            <p className="flex items-center gap-1.5 font-medium text-ink"><Sparkles size={14} />AI suggestion, not a fact: {s.kind === 'temperature' ? `make this lead ${s.value}` : s.value}</p>
            <p className="text-xs text-muted">{s.source} · {s.reason} · {ago(s.created_at)}</p>
            {canEdit && data.can_decide && (
              <div className="mt-2 flex gap-2">
                <Button size="sm" variant="primary" busy={busy} onClick={() => decide(s.id, 'accept')}>Confirm</Button>
                <Button size="sm" busy={busy} onClick={() => decide(s.id, 'dismiss')}>Dismiss</Button>
              </div>
            )}
          </div>
        ))}

        <ul className="divide-y divide-line rounded-xl border border-line text-sm">
          {!data.factors.length && <li className="px-3 py-2 text-muted">Nothing known yet. Budget, a project, a call or a reply all add points.</li>}
          {data.factors.map((f: any) => (
            <li key={f.key} className="flex items-center justify-between gap-2 px-3 py-1.5">
              <span className="min-w-0 truncate">{f.label}</span>
              <b className={cx('num shrink-0', f.points < 0 ? 'text-danger-ink' : 'text-ok-ink')}>{f.points > 0 ? '+' : ''}{f.points}</b>
            </li>
          ))}
        </ul>

        <div className="flex flex-wrap items-center gap-2 text-[13px] text-muted">
          {data.set_by
            ? <span><Badge tone="amber">{data.set_by.name === 'Earlier scoring' ? 'Kept from the earlier scoring' : 'Set by a person'}</Badge> {data.set_by.name}, {ago(data.set_by.at)}{data.set_by.note ? `: ${data.set_by.note}` : ''}</span>
            : <span>Temperature follows the score.</span>}
          {canEdit && data.can_decide && <Button size="sm" onClick={async () => setSetting(ask ? await ask() : {})}><Flame size={14} />Set temperature</Button>}
          {canEdit && data.can_decide && data.set_by && <Button size="sm" busy={busy} onClick={automatic}>Follow the score again</Button>}
          {!!data.events.length && <Button size="sm" variant="ghost" onClick={() => setHistory(true)}>Score history</Button>}
        </div>
      </div>
      {setting && <SetTemperature leadId={leadId} current={setting.part?.temperature ?? data.temperature} who={setting} onClose={() => { setSetting(null); void reload(); }} />}
      {history && (
        <Modal title="Score history" onClose={() => setHistory(false)} wide>
          <ul className="divide-y divide-line text-sm">
            {data.events.map((e: any) => (
              <li key={e.id} className="flex items-start gap-3 py-2">
                <b className={cx('num w-10 shrink-0 text-right', e.points < 0 ? 'text-danger-ink' : e.points > 0 ? 'text-ok-ink' : 'text-muted')}>{e.points > 0 ? '+' : ''}{e.points || '·'}</b>
                <div className="min-w-0 flex-1">
                  <p className="text-ink">{e.reason}</p>
                  <p className="text-xs text-muted">{e.source}{e.actor ? ` · ${e.actor}` : ''} · {ago(e.created_at)} · score {e.score_after}, {e.temperature_after}</p>
                </div>
              </li>
            ))}
          </ul>
        </Modal>
      )}
    </Card>
  );
}

function SetTemperature({ leadId, current, who, onClose }: { leadId: number; current: string; who: Who; onClose: () => void }) {
  const [t, setT] = useState(current);
  const [note, setNote] = useState('');
  const { busy, run } = useAction();
  const save = async () => { if (await run(() => api.post(`/leads/${leadId}/temperature`, { temperature: t, note, ...whoBody(who) }), 'Temperature set')) onClose(); };
  return (
    <Modal title={who.part ? `Temperature for ${who.part.name}` : 'Set temperature'} onClose={onClose}>
      <div className="space-y-3">
        <Select aria-label="Temperature" value={t} onChange={(e) => setT(e.target.value)}>
          <option value="Hot">Hot</option><option value="Warm">Warm</option><option value="Cold">Cold</option>
        </Select>
        <TextField label="Why (optional)" placeholder="e.g. Ready to book after the loan approval" maxLength={200} value={note} onChange={(e) => setNote(e.target.value)} />
        <p className="text-xs text-muted">The score keeps counting, but the temperature stays as you set it until someone hands it back to the score.</p>
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} onClick={save}>Save</Button></div>
      </div>
    </Modal>
  );
}
