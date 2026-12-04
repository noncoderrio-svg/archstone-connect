// AI Audit: a read-only record of what the AI assistant was asked, what it looked up, what it changed,
// what failed and what it cost. Admins only (the server checks every request). Words are shown already
// scrubbed by the server: phone numbers, emails and ID numbers are hidden. Opening a chat is recorded.
import { Download, Mic, ScrollText } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { actionSentence } from '../components/AuditLog.tsx';
import { DatePill, FilterBar, FilterPill, SearchBox, dateBounds, useFilters, type Option } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, CardHeader, Empty, ErrorNote, Modal, Notice, PageHeader, Spinner, Tabs, useAction, useTabParam } from '../components/ui.tsx';
import { ApiError, api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { dateTime } from '../lib/format.ts';

const TABS = ['chats', 'tools', 'failures', 'approvals', 'changes', 'cost', 'keep'] as const;
type Tab = (typeof TABS)[number];
const TAB_LABELS: Record<Tab, string> = {
  chats: 'Chats', tools: 'Tool calls', failures: 'Failures', approvals: 'Approvals', changes: 'Admin changes', cost: 'Cost', keep: 'Keep data',
};
const ONLY_ADMINS = 'Only admins can see this.';
const PAGE_SIZE = 50;
const IST = 5.5 * 3600000;

type Row = Record<string, any>;
interface ListResult { rows: Row[]; total: number }

const usd = (n: unknown) => { const v = Number(n ?? 0); return `$${v.toFixed(v >= 1 ? 2 : 4)}`; };
const num = (n: unknown) => Number(n ?? 0).toLocaleString('en-IN');
/** An instant from the date filter as the India day the server expects (YYYY-MM-DD). */
const istDay = (iso?: string) => (iso ? new Date(Date.parse(iso) + IST).toISOString().slice(0, 10) : '');
const forbidden = (e: unknown) => e instanceof ApiError && e.status === 403;
const opts = (pairs: [string, string][]): Option[] => pairs.map(([value, label]) => ({ value, label }));

/** Filter keys every list shares, plus the ones only some lists use. */
const FILTER_KEYS = ['date', 'from', 'to', 'user', 'q', 'status', 'tool', 'channel', 'kind'] as const;
type FilterKey = (typeof FILTER_KEYS)[number];

/** The query string for a list and its CSV download: the same filters for both. */
function queryFor(f: Record<FilterKey, string>, extra: readonly FilterKey[]): URLSearchParams {
  const q = new URLSearchParams();
  const b = dateBounds(f.date, f.from, f.to);
  if (b.from) q.set('from', istDay(b.from));
  if (b.to) q.set('to', istDay(b.to));
  if (f.user) q.set('user_id', f.user);
  if (f.q.trim()) q.set('q', f.q.trim().slice(0, 100));
  for (const k of extra) {
    if (!f[k]) continue;
    q.set(k, f[k]);
  }
  return q;
}

/** Loads a list in pages of 50; "Load more" adds the next page. A change of filters starts again. */
function usePaged(path: string | null) {
  const [rows, setRows] = useState<Row[]>([]);
  const [total, setTotal] = useState(0);
  const [error, setError] = useState<unknown>(null);
  const [loading, setLoading] = useState(false);
  const latest = useRef(0);
  const load = useCallback(async (offset: number) => {
    if (!path) return;
    const call = ++latest.current;
    setLoading(true);
    try {
      const sep = path.includes('?') ? '&' : '?';
      const r = await api.get<ListResult>(`${path}${sep}limit=${PAGE_SIZE}&offset=${offset}`);
      if (call !== latest.current) return;
      setRows((old) => (offset === 0 ? r.rows ?? [] : [...old, ...(r.rows ?? [])]));
      setTotal(Number(r.total ?? 0));
      setError(null);
    } catch (e) {
      if (call === latest.current) setError(e);
    } finally {
      if (call === latest.current) setLoading(false);
    }
  }, [path]);
  useEffect(() => { setRows([]); setTotal(0); void load(0); }, [load]);
  return { rows, total, error, loading, more: () => void load(rows.length), reload: () => void load(0) };
}

/** Like useApi, but keeps the error itself, so a 403 can say who may see this page. */
function useGet<T = Row>(path: string) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<unknown>(null);
  const latest = useRef(0);
  const load = useCallback(async () => {
    const call = ++latest.current;
    try {
      const r = await api.get<T>(path);
      if (call === latest.current) { setData(r); setError(null); }
    } catch (e) {
      if (call === latest.current) setError(e);
    }
  }, [path]);
  useEffect(() => { void load(); }, [load]);
  return { data, error, reload: () => void load() };
}

/** The words for an error: the admins-only line for a 403, else the server's message. */
const errorText = (e: unknown) => (forbidden(e) ? ONLY_ADMINS : (e as Error)?.message || 'Something went wrong. Please try again.');

/** Downloads the CSV for a view with the current filters. The server records every download. */
function DownloadCsv({ view, query }: { view: string; query: URLSearchParams }) {
  const { busy, run } = useAction();
  const download = () => run(async () => {
    const q = new URLSearchParams(query);
    q.set('view', view);
    q.set('format', 'csv');
    const res = await fetch(`/api/ai/audit/export?${q}`, { credentials: 'same-origin' });
    if (res.status === 403) throw new Error(ONLY_ADMINS);
    if (!res.ok) throw new Error((await res.json().catch(() => ({}))).error ?? 'The download failed. Please try again.');
    const link = document.createElement('a');
    link.href = URL.createObjectURL(await res.blob());
    link.download = /filename="(.+)"/.exec(res.headers.get('Content-Disposition') ?? '')?.[1] ?? `archstone-ai-${view}.csv`;
    document.body.append(link);
    link.click();
    link.remove();
    // Removing the file too soon can cancel the download, so it stays available for a while.
    setTimeout(() => URL.revokeObjectURL(link.href), 120000);
  }, 'Download started');
  return <Button size="sm" busy={busy} onClick={() => void download()}><Download size={14} />Download CSV</Button>;
}

interface Column { label: string; cell: (r: Row) => ReactNode; className?: string }

/** One table: scrolls sideways on a phone instead of squeezing the columns. */
function Table({ columns, rows, onOpen, rowKey }: { columns: Column[]; rows: Row[]; onOpen?: (r: Row) => void; rowKey: (r: Row) => string | number }) {
  return (
    <div className="scroll-thin overflow-x-auto">
      <table className="w-full min-w-[720px] text-[13px]">
        <thead>
          <tr className="border-b border-line text-left text-xs text-muted">
            {columns.map((c) => <th key={c.label} className="px-3 py-2 font-medium whitespace-nowrap">{c.label}</th>)}
          </tr>
        </thead>
        <tbody className="divide-y divide-line">
          {rows.map((r) => (
            <tr key={rowKey(r)} className={onOpen ? 'cursor-pointer hover:bg-surface-2' : undefined} onClick={onOpen ? () => onOpen(r) : undefined}
              tabIndex={onOpen ? 0 : undefined} onKeyDown={onOpen ? (e) => { if (e.key === 'Enter') onOpen(r); } : undefined}>
              {columns.map((c) => <td key={c.label} className={c.className ?? 'px-3 py-2 align-top break-words'}>{c.cell(r)}</td>)}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

const STATUS_TONE: Record<string, 'green' | 'info' | 'amber' | 'red' | 'neutral'> = {
  ok: 'green', done: 'green', proposed: 'info', pending: 'info', awaiting_approval: 'info', running: 'info',
  denied: 'amber', rejected: 'amber', cancelled: 'neutral', superseded: 'neutral', expired: 'neutral', stale: 'amber',
  error: 'red', invalid: 'red', failed: 'red',
};
const StatusBadge = ({ s }: { s?: string | null }) => (s ? <Badge tone={STATUS_TONE[s] ?? 'neutral'}>{s.replace(/_/g, ' ')}</Badge> : <span className="text-muted">—</span>);
const When = ({ at }: { at?: string | null }) => <span className="whitespace-nowrap text-muted">{dateTime(at)}</span>;
const Text = ({ t }: { t?: unknown }) => (t === null || t === undefined || t === '' ? <span className="text-muted">—</span> : <span className="break-words">{String(t)}</span>);

interface ListSpec {
  /** The path after /ai/audit/. */
  path: string;
  /** The export view name. */
  view: string;
  extra: readonly FilterKey[];
  columns: Column[];
  noun: string;
  rowKey?: (r: Row) => string | number;
}

/** A filtered, paged list with a CSV download. */
function AuditList({ tab, spec, people, pills, onOpen }: {
  tab: Tab; spec: ListSpec; people: Option[]; pills?: (f: Record<FilterKey, string>, set: (p: Partial<Record<FilterKey, string>>) => void) => ReactNode; onOpen?: (r: Row) => void;
}) {
  const { f, set, clear, activeCount } = useFilters(FILTER_KEYS, { prefix: `${tab}_` });
  const query = queryFor(f, spec.extra);
  const list = usePaged(`/ai/audit/${spec.path}?${query}`);
  if (forbidden(list.error)) return <Notice>{ONLY_ADMINS}</Notice>;
  return (
    <>
      <FilterBar search={<SearchBox placeholder="Search" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={clear}
        shown={list.rows.length} total={list.total} noun={spec.noun} trailing={<DownloadCsv view={spec.view} query={query} />}>
        <DatePill preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
        <FilterPill label="Person" value={f.user} options={people} onChange={(user) => set({ user })} />
        {pills?.(f, set)}
      </FilterBar>
      <Card>
        {list.error ? <div className="p-4"><ErrorNote onRetry={list.reload}>{errorText(list.error)}</ErrorNote></div>
          : !list.rows.length && list.loading ? <Spinner shape="list" />
          : !list.rows.length ? <Empty title="Nothing here" art="search">{activeCount ? 'Nothing matches these filters.' : 'Nothing has been recorded yet.'}</Empty>
          : <Table columns={spec.columns} rows={list.rows} onOpen={onOpen} rowKey={spec.rowKey ?? ((r) => r.id)} />}
        {list.rows.length > 0 && list.rows.length < list.total && (
          <div className="border-t border-line px-4 py-3 text-center">
            <Button size="sm" busy={list.loading} onClick={list.more}>Load more ({num(list.total - list.rows.length)} left)</Button>
          </div>
        )}
      </Card>
    </>
  );
}

// ---------- The lists ----------

const CHAT_COLUMNS: Column[] = [
  { label: 'Started', cell: (r) => <When at={r.created_at} /> },
  { label: 'Person', cell: (r) => <Text t={r.user_name} /> },
  { label: 'Chat', cell: (r) => <Text t={r.title || 'Untitled chat'} /> },
  { label: 'Questions', cell: (r) => <span className="num whitespace-nowrap">{num(r.questions)}{Number(r.voice_questions) > 0 && <span className="ml-1 inline-flex items-center gap-0.5 text-muted"><Mic size={12} />{num(r.voice_questions)}</span>}</span> },
  { label: 'Look-ups', cell: (r) => <span className="num">{num(r.tool_calls)}</span> },
  { label: 'Cost', cell: (r) => <span className="num">{usd(r.cost_usd)}</span> },
  { label: 'AI', cell: (r) => <Text t={r.providers} /> },
  { label: 'Last activity', cell: (r) => <When at={r.updated_at} /> },
];

const TOOL_COLUMNS: Column[] = [
  { label: 'When', cell: (r) => <When at={r.created_at} /> },
  { label: 'Person', cell: (r) => <Text t={r.user_name} /> },
  { label: 'Tool', cell: (r) => <span className="font-medium text-ink">{r.tool}</span> },
  { label: 'Kind', cell: (r) => (r.kind === 'change' ? <Badge tone="amber">change</Badge> : <Badge>look-up</Badge>) },
  { label: 'Status', cell: (r) => <StatusBadge s={r.status} /> },
  { label: 'Details asked for', cell: (r) => <code className="break-all text-muted">{typeof r.args === 'string' ? r.args : JSON.stringify(r.args ?? {})}</code> },
  { label: 'Rows', cell: (r) => <span className="num">{r.result_rows ?? '—'}</span> },
  { label: 'Time', cell: (r) => <span className="num whitespace-nowrap">{r.duration_ms != null ? `${num(r.duration_ms)} ms` : '—'}</span> },
  { label: 'Problem', cell: (r) => <Text t={r.error} /> },
  { label: 'Chat', cell: (r) => (r.conversation_id ? <span className="num">#{r.conversation_id}</span> : <span className="text-muted">—</span>) },
];

const FAILURE_KINDS: Record<string, string> = { job: 'Command run', action: 'Change card', tool: 'Tool call', usage: 'AI call' };
const FAILURE_COLUMNS: Column[] = [
  { label: 'When', cell: (r) => <When at={r.created_at} /> },
  { label: 'Kind', cell: (r) => <Badge tone="red">{FAILURE_KINDS[r.kind] ?? r.kind}</Badge> },
  { label: 'Person', cell: (r) => <Text t={r.user_name} /> },
  { label: 'What', cell: (r) => <Text t={r.what} /> },
  { label: 'Problem', cell: (r) => <Text t={r.error} /> },
];

const APPROVAL_COLUMNS: Column[] = [
  { label: 'Asked', cell: (r) => <When at={r.created_at} /> },
  { label: 'Asked by', cell: (r) => <Text t={r.requester_name} /> },
  { label: 'Change', cell: (r) => <><span className="font-medium text-ink">{r.tool}</span>{r.summary && <p className="text-muted break-words">{r.summary}</p>}</> },
  { label: 'Risk', cell: (r) => (r.risk === 'high' ? <Badge tone="red">high</Badge> : <Badge>{r.risk ?? 'normal'}</Badge>) },
  { label: 'Records', cell: (r) => <span className="num">{r.record_count ?? '—'}</span> },
  { label: 'Status', cell: (r) => <StatusBadge s={r.status} /> },
  { label: 'Decided by', cell: (r) => <Text t={[r.decided_by_name, r.decided_via ? `(${r.decided_via})` : ''].filter(Boolean).join(' ')} /> },
  { label: 'Approved by', cell: (r) => <Text t={r.approved_by_name} /> },
  { label: 'Reason', cell: (r) => <Text t={r.reason} /> },
  { label: 'Outcome', cell: (r) => <Text t={r.outcome} /> },
  { label: 'Expires', cell: (r) => <When at={r.expires_at} /> },
];

const CHANGE_COLUMNS: Column[] = [
  { label: 'When', cell: (r) => <When at={r.created_at} /> },
  { label: 'Who', cell: (r) => <Text t={r.actor_name ?? 'The system'} /> },
  { label: 'What', cell: (r) => <span className="font-medium text-ink" title={r.action}>{actionSentence(r.action)}</span> },
  { label: 'Details', cell: (r) => <Text t={r.detail} /> },
  { label: 'From', cell: (r) => <span className="text-muted">{r.ip || '—'}</span> },
];

// ---------- One chat, opened ----------

function ChatPanel({ id, onClose }: { id: number; onClose: () => void }) {
  const { data, error } = useGet(`/ai/audit/conversations/${id}`);
  const c = data?.conversation ?? {};
  const messages: Row[] = data?.messages ?? [];
  const tools: Row[] = data?.tool_calls ?? [];
  const usage: Row[] = data?.usage ?? [];
  const actions: Row[] = data?.actions ?? [];
  const cost = usage.reduce((sum, u) => sum + Number(u.cost_usd ?? 0), 0);
  return (
    <Modal title={data ? `Chat #${id}${c.user_name ? `, ${c.user_name}` : ''}` : `Chat #${id}`} onClose={onClose} wide>
      {error ? <ErrorNote>{errorText(error)}</ErrorNote> : !data ? <Spinner shape="detail" /> : (
        <div className="space-y-4 text-[13px]">
          <p className="text-muted">Started {dateTime(c.created_at)} · last activity {dateTime(c.updated_at)} · cost {usd(cost)}</p>
          <section>
            <h3 className="mb-1.5 text-[14px] font-semibold text-ink">Words</h3>
            {!messages.length ? <p className="text-muted">No words kept for this chat.</p> : (
              <ol className="space-y-2">
                {messages.map((m, i) => (
                  <li key={i} className={m.role === 'user' ? 'rounded-xl bg-surface-2 px-3 py-2' : 'px-3 py-1'}>
                    <p className="text-xs text-muted">
                      {m.role === 'user' ? 'Person' : 'Assistant'} · {dateTime(m.created_at)}
                      {m.via === 'voice' && <span className="ml-1.5 inline-flex items-center gap-0.5 rounded-full border border-line px-1.5 text-[11px]"><Mic size={11} />voice{m.lang ? ` ${m.lang}` : ''}</span>}
                    </p>
                    <p className="break-words whitespace-pre-wrap text-ink">{m.text}</p>
                  </li>
                ))}
              </ol>
            )}
          </section>
          {tools.length > 0 && (
            <section>
              <h3 className="mb-1.5 text-[14px] font-semibold text-ink">Look-ups and changes</h3>
              <ul className="divide-y divide-line">
                {tools.map((t, i) => (
                  <li key={t.id ?? i} className="py-1.5">
                    <span className="text-muted">{dateTime(t.created_at)}</span> · <span className="font-medium text-ink">{t.tool}</span> <StatusBadge s={t.status} />
                    <code className="ml-1 break-all text-muted">{typeof t.args === 'string' ? t.args : JSON.stringify(t.args ?? {})}</code>
                    {t.error && <span className="text-red-700 dark:text-red-300"> {t.error}</span>}
                  </li>
                ))}
              </ul>
            </section>
          )}
          {actions.length > 0 && (
            <section>
              <h3 className="mb-1.5 text-[14px] font-semibold text-ink">Change cards</h3>
              <ul className="divide-y divide-line">
                {actions.map((a, i) => (
                  <li key={a.id ?? i} className="py-1.5">
                    Card #{a.id} · <span className="font-medium text-ink">{a.tool}</span> <StatusBadge s={a.status} />
                    {a.decided_via && <span className="text-muted"> · by {a.decided_via}</span>}
                    {a.outcome && <span className="text-body"> · {a.outcome}</span>}
                  </li>
                ))}
              </ul>
            </section>
          )}
          {usage.length > 0 && (
            <section>
              <h3 className="mb-1.5 text-[14px] font-semibold text-ink">AI calls</h3>
              <ul className="divide-y divide-line">
                {usage.map((u, i) => (
                  <li key={u.id ?? i} className="flex flex-wrap justify-between gap-2 py-1.5">
                    <span><span className="text-muted">{dateTime(u.created_at)}</span> · {u.model ?? u.provider ?? 'AI'}{u.purpose === 'voice_stt' ? ' · speech to text' : ''}{Number(u.ok) === 0 ? ' · failed' : ''}</span>
                    <span className="num">{usd(u.cost_usd)}</span>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
      )}
    </Modal>
  );
}

// ---------- Cost ----------

function CostView() {
  const [days, setDays] = useState('30');
  const { data, error, reload } = useGet(`/ai/audit/cost?days=${days}`);
  const query = new URLSearchParams({ days });
  if (forbidden(error)) return <Notice>{ONLY_ADMINS}</Notice>;
  const split = data?.split ?? {};
  const byDay: Row[] = data?.by_user_day ?? [];
  const byMonth: Row[] = data?.by_month ?? [];
  const byUserMonth: Row[] = data?.by_user_month ?? [];
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <FilterPill label="Period" value={days} clearable={false} onChange={(d) => setDays(d || '30')}
          options={opts([['7', 'Last 7 days'], ['30', 'Last 30 days'], ['90', 'Last 90 days'], ['366', 'Last year']])} />
        <DownloadCsv view="cost" query={query} />
      </div>
      {error ? <ErrorNote onRetry={reload}>{errorText(error)}</ErrorNote> : !data ? <Spinner shape="list" /> : (
        <>
          <Card>
            <CardHeader title="Where the money goes" hint="Estimates in US dollars, from the prices in AI Command Center." />
            <div className="grid grid-cols-1 gap-3 px-4 pb-4 sm:grid-cols-3">
              {([['llm', 'AI answers'], ['stt', 'Speech to text'], ['tts', 'Read aloud']] as const).map(([k, label]) => (
                <div key={k} className="rounded-xl border border-line px-3 py-2">
                  <p className="text-xs text-muted">{label}</p>
                  <p className="num text-lg font-bold text-ink">{usd(split[k]?.cost_usd)}</p>
                  <p className="text-xs text-muted">
                    {k === 'tts' ? (split.tts?.note ?? 'Read aloud on the device, free') : `${num(split[k]?.calls)} calls · ${num(Number(split[k]?.input_tokens ?? 0) + Number(split[k]?.output_tokens ?? 0))} tokens`}
                  </p>
                </div>
              ))}
            </div>
          </Card>
          <Card>
            <CardHeader title="By month" />
            {!byMonth.length ? <p className="px-4 pb-4 text-[13px] text-muted">No AI use in this period.</p> : (
              <Table rows={byMonth} rowKey={(r) => r.month} columns={[
                { label: 'Month', cell: (r) => r.month },
                { label: 'Calls', cell: (r) => <span className="num">{num(r.calls)}</span> },
                { label: 'AI answers', cell: (r) => <span className="num">{usd(r.llm_cost_usd)}</span> },
                { label: 'Speech to text', cell: (r) => <span className="num">{usd(r.stt_cost_usd)}</span> },
                { label: 'Total', cell: (r) => <span className="num font-medium text-ink">{usd(r.cost_usd)}</span> },
              ]} />
            )}
          </Card>
          <Card>
            <CardHeader title="Per person per month" />
            {!byUserMonth.length ? <p className="px-4 pb-4 text-[13px] text-muted">No AI use in this period.</p> : (
              <Table rows={byUserMonth} rowKey={(r) => `${r.month}-${r.user_id}`} columns={[
                { label: 'Month', cell: (r) => r.month },
                { label: 'Person', cell: (r) => <Text t={r.user_name} /> },
                { label: 'Calls', cell: (r) => <span className="num">{num(r.calls)}</span> },
                { label: 'AI answers', cell: (r) => <span className="num">{usd(r.llm_cost_usd)}</span> },
                { label: 'Speech to text', cell: (r) => <span className="num">{usd(r.stt_cost_usd)}</span> },
                { label: 'Total', cell: (r) => <span className="num font-medium text-ink">{usd(r.cost_usd)}</span> },
              ]} />
            )}
          </Card>
          <Card>
            <CardHeader title="Per person per day" />
            {!byDay.length ? <p className="px-4 pb-4 text-[13px] text-muted">No AI use in this period.</p> : (
              <Table rows={byDay} rowKey={(r) => `${r.day}-${r.user_id}`} columns={[
                { label: 'Day', cell: (r) => r.day },
                { label: 'Person', cell: (r) => <Text t={r.user_name} /> },
                { label: 'Calls', cell: (r) => <span className="num">{num(r.calls)}</span> },
                { label: 'AI answers', cell: (r) => <span className="num">{usd(r.llm_cost_usd)}</span> },
                { label: 'Speech to text', cell: (r) => <span className="num">{usd(r.stt_cost_usd)}</span> },
                { label: 'Total', cell: (r) => <span className="num font-medium text-ink">{usd(r.cost_usd)}</span> },
              ]} />
            )}
          </Card>
        </>
      )}
    </div>
  );
}

// ---------- Keep data ----------

const TABLE_NAMES: Record<string, string> = {
  ai_conversations: 'Chats', ai_messages: 'Chat words', ai_tool_calls: 'Tool calls', ai_usage: 'AI calls and cost', ai_pending_actions: 'Change cards', ai_jobs: 'Command runs',
};

function KeepView() {
  const { data, error, reload } = useGet('/ai/audit/retention');
  if (forbidden(error)) return <Notice>{ONLY_ADMINS}</Notice>;
  if (error) return <ErrorNote onRetry={reload}>{errorText(error)}</ErrorNote>;
  if (!data) return <Spinner shape="list" />;
  const s = data.settings ?? {};
  const keepAudit = Number(s.audit_retention_days ?? 0);
  return (
    <div className="space-y-4">
      <Card>
        <CardHeader title="How long AI records are kept" hint="Old records are removed once an hour. The CRM audit log is never removed." />
        <div className="space-y-2 px-4 pb-4 text-[13px]">
          <p>Chats and their words: <b className="num">{num(s.retention_days)}</b> days.</p>
          <p>Tool calls and cost logs: <b>{keepAudit > 0 ? `${num(Math.max(keepAudit, 62))} days` : 'kept for ever'}</b>{keepAudit > 0 && keepAudit < 62 ? ' (never less than 62 days)' : ''}.</p>
          <Link to="/ai-center" className="font-medium text-brand-ink underline">Change in AI Command Center</Link>
        </div>
      </Card>
      <Card>
        <CardHeader title="What is stored now" />
        <Table rows={data.tables ?? []} rowKey={(r) => r.name} columns={[
          { label: 'Records', cell: (r) => TABLE_NAMES[r.name] ?? r.name },
          { label: 'Count', cell: (r) => <span className="num">{num(r.rows)}</span> },
          { label: 'Oldest', cell: (r) => <When at={r.oldest} /> },
        ]} />
      </Card>
    </div>
  );
}

// ---------- The page ----------

export default function AiAudit() {
  const { user } = useAuth();
  const [tab, setTab] = useTabParam<Tab>(TABS, 'chats');
  const [open, setOpen] = useState<number | null>(null);
  const isAdmin = user?.role === 'admin';
  const { data: directory } = useApi<{ users: { id: number; name: string }[] }>(isAdmin ? '/directory' : null);
  const { data: exec } = useApi<{ tools: { name: string; label: string }[] }>(isAdmin ? '/ai/exec/settings' : null);
  const people: Option[] = directory?.users.map((u) => ({ value: String(u.id), label: u.name })) ?? [];
  const toolOptions: Option[] = exec?.tools?.map((t) => ({ value: t.name, label: t.label || t.name })) ?? [];

  const specs: Record<'chats' | 'tools' | 'failures' | 'approvals' | 'changes', ListSpec> = {
    chats: { path: 'conversations', view: 'conversations', extra: ['channel'], columns: CHAT_COLUMNS, noun: 'chats' },
    tools: { path: 'tool-calls', view: 'tool_calls', extra: ['tool', 'status'], columns: TOOL_COLUMNS, noun: 'tool calls' },
    failures: { path: 'failures', view: 'failures', extra: ['kind'], columns: FAILURE_COLUMNS, noun: 'failures', rowKey: (r) => `${r.kind}-${r.id}` },
    approvals: { path: 'approvals', view: 'approvals', extra: ['status'], columns: APPROVAL_COLUMNS, noun: 'cards' },
    changes: { path: 'changes', view: 'changes', extra: [], columns: CHANGE_COLUMNS, noun: 'changes' },
  };

  return (
    <Page>
      <PageHeader title="AI Audit" icon={<ScrollText size={20} />} tone="violet"
        subtitle="Words are shown with phone numbers, emails and ID numbers hidden. Opening a chat is recorded." />
      {!isAdmin ? <Notice>{ONLY_ADMINS}</Notice> : (
        <div className="space-y-4">
          <Tabs<Tab> label="AI Audit" value={tab} onChange={(t) => setTab(t)} tabs={TABS.map((t) => ({ value: t, label: TAB_LABELS[t] }))} />
          {tab === 'chats' && (
            <AuditList key="chats" tab="chats" spec={specs.chats} people={people} onOpen={(r) => setOpen(Number(r.id))}
              pills={(f, set) => <FilterPill label="Spoken or typed" value={f.channel} options={opts([['voice', 'Spoken'], ['text', 'Typed']])} onChange={(channel) => set({ channel })} />} />
          )}
          {tab === 'tools' && (
            <AuditList key="tools" tab="tools" spec={specs.tools} people={people}
              pills={(f, set) => (
                <>
                  <FilterPill label="Tool" value={f.tool} options={toolOptions} onChange={(tool) => set({ tool })} />
                  <FilterPill label="Status" value={f.status} onChange={(status) => set({ status })}
                    options={opts([['ok', 'Done'], ['proposed', 'Card made'], ['denied', 'Refused'], ['invalid', 'Bad request'], ['error', 'Error'], ['failed', 'Failed']])} />
                </>
              )} />
          )}
          {tab === 'failures' && (
            <AuditList key="failures" tab="failures" spec={specs.failures} people={people}
              pills={(f, set) => <FilterPill label="Kind" value={f.kind} onChange={(kind) => set({ kind })} options={opts(Object.entries(FAILURE_KINDS))} />} />
          )}
          {tab === 'approvals' && (
            <AuditList key="approvals" tab="approvals" spec={specs.approvals} people={people}
              pills={(f, set) => (
                <FilterPill label="Status" value={f.status} onChange={(status) => set({ status })} options={opts([
                  ['awaiting_approval', 'Waiting for an admin'], ['running', 'Running'], ['done', 'Done'], ['failed', 'Failed'],
                  ['rejected', 'Rejected'], ['expired', 'Expired'], ['cancelled', 'Cancelled'],
                ])} />
              )} />
          )}
          {tab === 'changes' && <AuditList key="changes" tab="changes" spec={specs.changes} people={people} />}
          {tab === 'cost' && <CostView />}
          {tab === 'keep' && <KeepView />}
        </div>
      )}
      {open !== null && <ChatPanel id={open} onClose={() => setOpen(null)} />}
    </Page>
  );
}
