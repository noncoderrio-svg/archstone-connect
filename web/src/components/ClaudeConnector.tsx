// The Claude connector (read-only MCP): the admin card in Settings → Integrations, and "My Claude connection" in My Account.
import { Copy, Sparkles } from 'lucide-react';
import { api, useApi } from '../lib/api.ts';
import { dateTime } from '../lib/format.ts';
import { Badge, Button, Card, CardHeader, IconButton, Notice, Switch, useAction, useConfirm } from './ui.tsx';

interface Connection { id: number; user_id: number; user_name: string; client_name: string; connected_at: string; last_used_at: string | null }
interface State { enabled: boolean; address: string; allowed: boolean; can_manage: boolean; mine: Connection[]; connections?: Connection[] }

const STEPS = [
  'In Claude: Customize → Connectors → Add custom connector.',
  'Paste this address, then tap Connect.',
  'Sign in with your CRM account and tap Allow.',
];

function ConnectionList({ items, reload, showName }: { items: Connection[]; reload: () => void; showName: boolean }) {
  const { busy, run } = useAction();
  const confirm = useConfirm();
  const revoke = async (c: Connection) => {
    const ok = await confirm({ title: showName ? `Disconnect Claude for ${c.user_name}?` : 'Disconnect Claude?', body: 'Claude will stop reading CRM data at once. Connecting again needs a new sign-in.', confirmLabel: 'Disconnect', danger: true });
    if (!ok) return;
    if (await run(() => api.post(`/claude-connector/grants/${c.id}/revoke`), 'Disconnected')) reload();
  };
  if (!items.length) return <p className="text-sm text-muted">{showName ? 'Nobody has connected Claude yet.' : 'Claude is not connected to your account.'}</p>;
  return (
    <ul className="divide-y divide-line rounded-xl border border-line">
      {items.map((c) => (
        <li key={c.id} className="flex flex-wrap items-center gap-3 px-3 py-2.5">
          <div className="min-w-0 flex-1 basis-48">
            <p className="font-medium text-ink">{showName ? c.user_name : c.client_name || 'Claude'}</p>
            <p className="text-[13px] text-muted">Connected {dateTime(c.connected_at)} · {c.last_used_at ? `last used ${dateTime(c.last_used_at)}` : 'not used yet'}</p>
          </div>
          <Button size="sm" variant="danger" busy={busy} onClick={() => void revoke(c)}>{showName ? 'Revoke' : 'Disconnect'}</Button>
        </li>
      ))}
    </ul>
  );
}

function Address({ address }: { address: string }) {
  const { run } = useAction();
  return (
    <div className="flex items-center gap-2">
      <code className="min-w-0 flex-1 rounded-lg bg-surface-2 px-2.5 py-2 text-[13px] break-all text-body">{address}</code>
      <IconButton label="Copy address" onClick={() => run(() => navigator.clipboard.writeText(address), 'Address copied')}><Copy size={16} /></IconButton>
    </div>
  );
}

function Steps() {
  return (
    <ol className="list-decimal space-y-1 pl-5 text-sm text-body">
      {STEPS.map((s) => <li key={s}>{s}</li>)}
    </ol>
  );
}

/** Settings → Integrations. Admins (settings permission) switch it on and see everyone's connections. */
export function ClaudeConnectorCard() {
  const { data, reload } = useApi<State>('/claude-connector');
  const { busy, run } = useAction();
  if (!data || !data.can_manage) return null;
  const toggle = async (next: boolean) => {
    if (await run(() => api.put('/claude-connector/settings', { enabled: next }), next ? 'Claude connector switched on' : 'Claude connector switched off')) void reload();
  };
  return (
    <Card tone="violet" className="max-w-3xl">
      <CardHeader tone="violet" icon={<Sparkles size={16} />} title="Claude (MCP connector)"
        hint="Lets people ask Claude about CRM results, read-only, as themselves." action={<Switch label="Claude connector" checked={data.enabled} busy={busy} onChange={(v) => void toggle(v)} />} />
      <div className="space-y-3 px-4 pb-4">
        <div className="flex items-center gap-2">
          <Badge tone={data.enabled ? 'green' : 'neutral'}>{data.enabled ? 'On' : 'Off'}</Badge>
          <span className="text-[13px] text-muted">{data.enabled ? 'People with the permission "Use Archstone in Claude" can connect.' : 'Off: Claude cannot sign in or read anything.'}</span>
        </div>
        <div>
          <p className="mb-1 text-[13px] font-medium text-ink">Address to paste in Claude</p>
          <Address address={data.address} />
        </div>
        <Steps />
        <Notice>Turn on your Meta Ads connector in Claude too, so it can compare ad figures with CRM results.</Notice>
        <p className="text-[13px] text-muted">Claude sees only what each person can see in the CRM, never phone numbers or emails, and cannot change anything. Give the permission on the Permissions page.</p>
        <div>
          <p className="mb-1 text-[13px] font-medium text-ink">Connected people</p>
          <ConnectionList items={data.connections ?? []} reload={() => void reload()} showName />
        </div>
      </div>
    </Card>
  );
}

/** My Account: each person sees and disconnects their own connection. */
export function MyClaudeConnection() {
  const { data, reload } = useApi<State>('/claude-connector');
  if (!data || (!data.allowed && !data.mine.length)) return null;
  return (
    <Card tone="violet" className="p-4">
      <h2 className="flex items-center gap-2 text-[15px] font-semibold"><Sparkles size={16} />Claude connection</h2>
      <p className="mt-1 mb-3 text-sm text-muted">Ask Claude about your CRM work. It reads only what you can see and cannot change anything.</p>
      <div className="space-y-3">
        {data.enabled && data.allowed && <><Address address={data.address} /><Steps /></>}
        {!data.enabled && <p className="text-sm text-muted">An admin has not switched the Claude connector on yet.</p>}
        <ConnectionList items={data.mine} reload={() => void reload()} showName={false} />
      </div>
    </Card>
  );
}
