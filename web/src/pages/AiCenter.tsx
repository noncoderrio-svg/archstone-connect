import { BrainCircuit, CircleDollarSign, KeyRound, ListChecks, ScrollText, Wrench } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { ROLE_LABELS, type Role } from '../../../shared/domain.ts';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, CardHeader, Chip, ErrorNote, Field, Input, Notice, PageHeader, Segmented, Spinner, Switch, Textarea, cx, useAction } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';

type Provider = 'auto' | 'claude' | 'gemini';
type Effort = 'low' | 'medium' | 'high';
interface Price { input: number; output: number; cache_read: number; cache_write: number }
interface Settings {
  provider: Provider; fallback: boolean; claude_model: string; fast_model: string; effort: Effort; instructions: string;
  max_tool_calls: number; max_output_tokens: number; daily_budget_usd: number; monthly_budget_usd: number; user_daily_budget_usd: number;
  retention_days: number; prices: Record<string, Price>; tools: Record<string, { enabled: boolean; roles: Role[] }>;
}
interface Tool { name: string; label: string; description: string; kind: string; permission: string | null; feature: string | null; fixed_roles: Role[] | null }
interface State {
  settings: Settings; keys: { claude: boolean; gemini: boolean }; models: { claude: string; gemini: string }; which_ai: Provider;
  order: ('claude' | 'gemini')[]; budget: { today: number; month: number; user_today: number }; roles: Role[]; tools: Tool[];
}

const AI = { claude: 'Claude', gemini: 'Gemini' } as const;
const dearest = (prices: Record<string, Price>): Price => {
  const all = Object.values(prices);
  const top = (k: keyof Price) => (all.length ? Math.max(...all.map((p) => p[k])) : 0);
  return { input: top('input'), output: top('output'), cache_read: top('cache_read'), cache_write: top('cache_write') };
};
const usd = (n: number) => `$${(n ?? 0).toFixed(n >= 1 ? 2 : 4)}`;

function NumberField({ label, hint, value, onChange, step = 1, min = 0 }: { label: string; hint?: string; value: number; onChange: (n: number) => void; step?: number; min?: number }) {
  return (
    <Field label={label} hint={hint}>
      {(id) => <Input id={id} type="number" inputMode="decimal" min={min} step={step} value={Number.isFinite(value) ? value : 0} onChange={(e) => onChange(Number(e.target.value))} className="w-40" />}
    </Field>
  );
}

function Usage() {
  const { data, error } = useApi<any>('/ai/exec/usage?days=30', ['ai']);
  if (error) return <ErrorNote>{error}</ErrorNote>;
  if (!data) return <Spinner shape="list" />;
  const t = data.totals ?? {};
  return (
    <Card className="mb-4">
      <CardHeader icon={<CircleDollarSign size={16} />} title="Usage, last 30 days" hint="Costs are estimates from the prices below, in US dollars." />
      <div className="space-y-4 px-4 pb-4">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[['AI calls', t.calls ?? 0], ['Chats', t.conversations ?? 0], ['Estimated cost', usd(t.cost_usd ?? 0)], ['Tokens read from cache', (t.cache_read_tokens ?? 0).toLocaleString('en-IN')]].map(([k, v]) => (
            <div key={String(k)} className="rounded-xl border border-line px-3 py-2"><p className="text-xs text-muted">{k}</p><p className="num text-lg font-bold text-ink">{v}</p></div>
          ))}
        </div>
        {!!data.by_user?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">By person</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.by_user.map((u: any) => <li key={u.id ?? 'x'} className="flex justify-between py-1.5"><span>{u.name ?? 'Unknown'} <span className="text-muted">· {ROLE_LABELS[u.role as Role] ?? u.role}</span></span><span className="num">{u.calls} calls · {usd(u.cost_usd)}</span></li>)}
            </ul>
          </div>
        )}
        {!!data.by_model?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">By model</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.by_model.map((m: any) => <li key={`${m.provider}-${m.model}`} className="flex justify-between py-1.5"><span>{m.model}</span><span className="num">{m.calls} calls · {usd(m.cost_usd)}</span></li>)}
            </ul>
          </div>
        )}
        {!!data.tools?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">Tools used</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.tools.map((x: any) => <li key={x.tool} className="flex justify-between py-1.5"><span>{x.tool}</span><span className="num">{x.calls} · {x.denied ? `${x.denied} refused · ` : ''}{x.failed ? `${x.failed} failed · ` : ''}{x.avg_ms} ms</span></li>)}
            </ul>
          </div>
        )}
        {!!data.recent_tool_calls?.length && (
          <details>
            <summary className="cursor-pointer text-[13px] font-bold text-ink">Latest tool calls</summary>
            <ul className="mt-2 divide-y divide-line text-[12.5px]">
              {data.recent_tool_calls.map((c: any) => (
                <li key={c.id} className="py-1.5">
                  <span className="text-muted">{c.created_at} · {c.user_name}</span> · <span className="font-medium text-ink">{c.tool}</span>{' '}
                  <Badge tone={c.status === 'ok' ? 'green' : c.status === 'denied' ? 'amber' : 'red'}>{c.status}</Badge>
                  <code className="ml-1 break-all text-muted">{c.args}</code>{c.error && <span className="text-red-700 dark:text-red-300"> {c.error}</span>}
                </li>
              ))}
            </ul>
          </details>
        )}
        {!t.calls && <p className="text-[13px] text-muted">No AI questions yet.</p>}
      </div>
    </Card>
  );
}

export default function AiCenter() {
  const { data, error, reload } = useApi<State>('/ai/exec/settings');
  const [s, setS] = useState<Settings | null>(null);
  const { busy, run } = useAction();
  useEffect(() => { if (data) setS(data.settings); }, [data]);
  if (error) return <Page><ErrorNote onRetry={reload}>{error}</ErrorNote></Page>;
  if (!data || !s) return <Page><Spinner /></Page>;

  const set = <K extends keyof Settings>(k: K, v: Settings[K]) => setS({ ...s, [k]: v });
  const toolSwitch = (name: string) => s.tools[name] ?? { enabled: true, roles: [] };
  const setTool = (name: string, next: { enabled: boolean; roles: Role[] }) => set('tools', { ...s.tools, [name]: next });
  const save = async () => {
    const out = await run(() => api.put<State>('/ai/exec/settings', s), 'AI settings saved');
    if (out) { setS(out.settings); void reload(); }
  };
  const noKey = !data.keys.claude && !data.keys.gemini;

  return (
    <Page>
      <PageHeader title="AI Command Center" subtitle="How the AI assistant thinks, what it may look up, and what it may spend." icon={<BrainCircuit size={20} />} tone="violet"
        actions={<Button variant="primary" busy={busy} onClick={() => void save()}>Save changes</Button>} />

      <Card className="mb-4">
        <CardHeader icon={<KeyRound size={16} />} title="AI connections" hint="Keys are stored encrypted on the server and never shown to anyone, including admins." />
        <div className="space-y-2 px-4 pb-4 text-[13px]">
          <p>Claude: {data.keys.claude ? <Badge tone="green">connected</Badge> : <Badge>no key</Badge>} <span className="text-muted">model {data.models.claude}</span></p>
          <p>Gemini: {data.keys.gemini ? <Badge tone="green">connected</Badge> : <Badge>no key</Badge>} <span className="text-muted">model {data.models.gemini}</span></p>
          <p className="text-muted">Order for questions now: {data.order.length ? data.order.map((o) => AI[o]).join(', then ') : 'none'}.</p>
          {noKey && <Notice>No AI key yet, so the assistant is off.</Notice>}
          <Link to="/settings?tab=Integrations" className="font-medium text-brand-ink underline">Add or change keys in Settings → Integrations</Link>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<BrainCircuit size={16} />} title="The brain" />
        <div className="grid gap-4 px-4 pb-4 sm:grid-cols-2">
          <div className="space-y-2 sm:col-span-2">
            <p className="text-[13px] font-bold text-ink">Main AI</p>
            <Segmented<Provider> label="Main AI" value={s.provider} onChange={(v) => set('provider', v)} options={[
              { value: 'auto', label: 'Same as Settings' }, { value: 'claude', label: 'Claude' }, { value: 'gemini', label: 'Gemini' },
            ]} />
            <div className="flex items-center gap-1">
              <Switch label="If the main AI is down, try the other one" checked={s.fallback} onChange={(v) => set('fallback', v)} />
              <span className="text-[13px] text-body">If the main AI is down, try the other one</span>
            </div>
          </div>
          <Field label="Claude model" hint={`Empty: ${data.models.claude}`}>
            {(id) => <Input id={id} value={s.claude_model} placeholder={data.models.claude} onChange={(e) => set('claude_model', e.target.value.trim())} />}
          </Field>
          <Field label="Fast model for short look-ups" hint="Optional, e.g. claude-haiku-5-5. Longer or 'why / plan / compare' questions still use the main model.">
            {(id) => <Input id={id} value={s.fast_model} placeholder="off" onChange={(e) => set('fast_model', e.target.value.trim())} />}
          </Field>
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Thinking effort (Claude)</p>
            <Segmented<Effort> label="Thinking effort" value={s.effort} onChange={(v) => set('effort', v)} options={[
              { value: 'low', label: 'Low' }, { value: 'medium', label: 'Medium' }, { value: 'high', label: 'High' },
            ]} />
            <p className="text-xs text-muted">Higher is slower and costs more.</p>
          </div>
          <div className="flex flex-wrap gap-4">
            <NumberField label="Look-ups per question" value={s.max_tool_calls} min={1} onChange={(n) => set('max_tool_calls', n)} />
            <NumberField label="Longest answer (tokens)" value={s.max_output_tokens} min={512} step={256} onChange={(n) => set('max_output_tokens', n)} />
          </div>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<CircleDollarSign size={16} />} title="Budgets" hint="In US dollars. 0 means no limit. When a limit is reached the assistant stops answering until the next day or month (India time)." />
        <div className="space-y-3 px-4 pb-4">
          <div className="flex flex-wrap gap-4">
            <NumberField label="Per day, whole company" step={0.5} value={s.daily_budget_usd} onChange={(n) => set('daily_budget_usd', n)} />
            <NumberField label="Per month, whole company" step={1} value={s.monthly_budget_usd} onChange={(n) => set('monthly_budget_usd', n)} />
            <NumberField label="Per person per day" step={0.1} value={s.user_daily_budget_usd} onChange={(n) => set('user_daily_budget_usd', n)} />
          </div>
          <p className="text-[13px] text-muted">Spent today {usd(data.budget.today)} · this month {usd(data.budget.month)}</p>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<ScrollText size={16} />} title="Company instructions" hint="Added to every conversation. Example: 'Always suggest a site visit for Hot leads. Our office closes at 7 pm.'" />
        <div className="space-y-3 px-4 pb-4">
          <Textarea aria-label="Company instructions" rows={5} maxLength={4000} value={s.instructions} onChange={(e) => set('instructions', e.target.value)} className="w-full" />
          <NumberField label="Keep chats for (days)" value={s.retention_days} min={1} onChange={(n) => set('retention_days', n)} />
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<Wrench size={16} />} title="What the AI may look up" hint="These tools only read. Each one also follows the person's own CRM permissions and lead visibility; switching a role on here never gives more access than the CRM does." />
        <ul className="divide-y divide-line px-4 pb-2">
          {data.tools.map((t) => {
            const sw = toolSwitch(t.name);
            return (
              <li key={t.name} className="py-3">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0">
                    <p className="font-bold text-ink">{t.label} <Badge>read only</Badge></p>
                    <p className="text-[13px] text-muted">{t.description}</p>
                    {(t.permission || t.feature || t.fixed_roles) && (
                      <p className="mt-0.5 text-xs text-muted">
                        {t.permission && <>Needs the “{t.permission}” permission. </>}{t.feature && <>Part: {t.feature}. </>}{t.fixed_roles && <>Only {t.fixed_roles.map((r) => ROLE_LABELS[r]).join(', ')}.</>}
                      </p>
                    )}
                  </div>
                  <Switch label={`Allow ${t.label}`} checked={sw.enabled} onChange={(v) => setTool(t.name, { ...sw, enabled: v })} />
                </div>
                {sw.enabled && (
                  <div className="mt-2 flex flex-wrap items-center gap-1.5">
                    <span className="text-xs text-muted">Roles:</span>
                    <Chip pressed={!sw.roles.length} onClick={() => setTool(t.name, { ...sw, roles: [] })}>Everyone allowed by the CRM</Chip>
                    {data.roles.map((r) => (
                      <Chip key={r} pressed={sw.roles.includes(r)} onClick={() => setTool(t.name, { ...sw, roles: sw.roles.includes(r) ? sw.roles.filter((x) => x !== r) : [...sw.roles, r] })}>{ROLE_LABELS[r]}</Chip>
                    ))}
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<ListChecks size={16} />} title="Prices" hint="US dollars per million tokens, used for the cost estimates and budgets. Check your provider's price page and correct them here." />
        <div className="overflow-x-auto px-4 pb-4">
          <table className="w-full text-[13px]">
            <thead><tr className="text-left text-muted"><th className="py-1 pr-2">Model</th><th>Input</th><th>Output</th><th>Cache read</th><th>Cache write</th></tr></thead>
            <tbody>
              {Object.entries(s.prices).map(([model, p]) => (
                <tr key={model}>
                  <td className="py-1 pr-2 font-medium text-ink">{model}</td>
                  {(['input', 'output', 'cache_read', 'cache_write'] as const).map((k) => (
                    <td key={k} className="pr-2">
                      <Input aria-label={`${model} ${k}`} type="number" min={0} step={0.01} value={p[k]} className={cx('w-24')}
                        onChange={(e) => set('prices', { ...s.prices, [model]: { ...p, [k]: Number(e.target.value) } })} />
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
          {/* A new model starts at the dearest prices in the table, so it is never free by mistake; correct them after adding. */}
          <AddModel onAdd={(m) => set('prices', { ...s.prices, [m]: dearest(s.prices) })} />
        </div>
      </Card>

      <Usage />
      <div className="flex justify-end"><Button variant="primary" busy={busy} onClick={() => void save()}>Save changes</Button></div>
    </Page>
  );
}

function AddModel({ onAdd }: { onAdd: (model: string) => void }) {
  const [name, setName] = useState('');
  const ok = /^[\w.-]{2,60}$/.test(name);
  return (
    <div className="mt-2 flex items-center gap-2">
      <Input aria-label="Model name" placeholder="Add a model, e.g. claude-sonnet-5-5" value={name} onChange={(e) => setName(e.target.value.trim())} className="w-72" />
      <Button disabled={!ok} onClick={() => { onAdd(name); setName(''); }}>Add</Button>
    </div>
  );
}
