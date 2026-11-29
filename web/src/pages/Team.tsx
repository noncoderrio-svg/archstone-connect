import { Copy, Crosshair, Gauge, KeyRound, ListChecks, Pause, Pencil, Play, Plus, ShieldCheck, ShieldOff, Users } from 'lucide-react';
import { useState, type FormEvent, type ReactNode } from 'react';
import { LANGUAGES, ROLES, ROLE_LABELS, MANAGER_ROLES, type Role } from '../../../shared/domain.ts';
import { CountTabs, FilterBar, FilterPill, SearchBox, filterRows, optionsFrom, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { Avatar, Badge, Button, Card, CardHeader, Empty, ErrorNote, Menu, Modal, Notice, PageHeader, Progress, SelectField, Spinner, Stat, Tabs, TextField, cx, useAction, useCardLink, useToast } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { useCanOpen } from '../components/Layout.tsx';
import { useAuth } from '../lib/auth.tsx';
import { dateTime } from '../lib/format.ts';
import { RolePermissions, UserPermissions } from './Permissions.tsx';

function PasswordModal({ value, onClose }: { value: string; onClose: () => void }) {
  const toast = useToast();
  return (
    <Modal title="Temporary password" onClose={onClose}>
      <Notice>This is shown only once. Share it privately. The person must change it at first login.</Notice>
      <div className="mt-3 flex items-center gap-2 rounded-lg bg-surface-2 px-3 py-2">
        <code className="flex-1 break-all text-ink">{value}</code>
        <Button size="sm" onClick={async () => { await navigator.clipboard.writeText(value); toast('Copied'); }}><Copy size={14} />Copy</Button>
      </div>
      <div className="mt-3 flex justify-end"><Button variant="primary" onClick={onClose}>Done</Button></div>
    </Modal>
  );
}


/** A team member's row: tap anywhere to open their performance page. Edit, menus and buttons keep their own action. */
function PersonRow({ u, className, children }: { u: any; className?: string; children: ReactNode }) {
  const canOpen = useCanOpen();
  const link = useCardLink({ to: `/performance?owner=${u.id}`, label: `Open performance of ${u.name}`, disabled: !canOpen('/performance') });
  return <li {...link} className={cx(link.className, className)}>{children}</li>;
}

function PersonRowDiv({ u, className, children }: { u: any; className?: string; children: ReactNode }) {
  const canOpen = useCanOpen();
  const link = useCardLink({ to: `/performance?owner=${u.id}`, label: `Open performance of ${u.name}`, disabled: !canOpen('/performance') });
  return <div {...link} className={cx(link.className, className)}>{children}</div>;
}

function TreeNode({ person, all, depth, onEdit, onMove }: { person: any; all: any[]; depth: number; onEdit: (u: any) => void; onMove: (u: any) => void }) {
  const reports = all.filter((u) => u.manager_id === person.id);
  const below = (id: number): number => all.filter((u) => u.manager_id === id).reduce((sum, u) => sum + 1 + below(u.id), 0);
  return (
    <li>
      <PersonRowDiv u={person} className="flex flex-wrap items-center gap-2.5 py-2 pr-6">
        <Avatar name={person.name} size="sm" />
        <div className="min-w-0 flex-1">
          <p className="truncate font-medium text-ink">{person.name}{person.status === 'paused' && <span className="ml-2"><Badge tone="red">Paused</Badge></span>}</p>
          <p className="text-[13px] text-muted">{ROLE_LABELS[person.role as keyof typeof ROLE_LABELS]}{reports.length ? ` · ${below(person.id)} in team` : ''}</p>
        </div>
        <span className="flex gap-1.5">
          {!!reports.length && <Button size="sm" onClick={() => onMove(person)}>Move team</Button>}
          <Button size="sm" onClick={() => onEdit(person)}>Edit</Button>
        </span>
      </PersonRowDiv>
      {!!reports.length && (
        <ul className={depth < 3 ? 'ml-3 border-l-2 border-brand/25 pl-3 sm:ml-5 sm:pl-4' : 'border-l-2 border-line pl-2'}>
          {reports.map((u) => <TreeNode key={u.id} person={u} all={all} depth={depth + 1} onEdit={onEdit} onMove={onMove} />)}
        </ul>
      )}
    </li>
  );
}

function Structure({ users, onEdit, reload }: { users: any[]; onEdit: (u: any) => void; reload: () => void }) {
  const [moving, setMoving] = useState<any>(null);
  const [target, setTarget] = useState('');
  const { busy, run } = useAction();
  const known = new Set(users.map((u) => u.id));
  const roots = users.filter((u) => !u.manager_id || !known.has(u.manager_id));
  const linked = users.some((u) => u.manager_id);
  const teamIds = (id: number): number[] => users.filter((u) => u.manager_id === id).flatMap((u) => [u.id, ...teamIds(u.id)]);
  const move = async () => {
    const r = await run(() => api.post(`/users/${moving.id}/move-team`, { manager_id: target ? Number(target) : null }));
    if (r) { setMoving(null); setTarget(''); reload(); }
  };
  return (
    <Card tone="info" className="p-4">
      {!linked && <div className="mb-3"><Notice>No reporting lines yet, so access works by role. Edit each person and choose who they report to. Managers then see only their own team.</Notice></div>}
      <ul className="divide-y divide-line">
        {roots.map((u) => <TreeNode key={u.id} person={u} all={users} depth={0} onEdit={onEdit} onMove={(p) => { setTarget(''); setMoving(p); }} />)}
      </ul>
      {moving && (
        <Modal title={`Move ${moving.name}'s team`} onClose={() => setMoving(null)}>
          <SelectField label="New manager" value={target} onChange={(e) => setTarget(e.target.value)}>
            <option value="">No manager</option>
            {users.filter((u) => MANAGER_ROLES.includes(u.role) && u.status === 'active' && u.id !== moving.id && !teamIds(moving.id).includes(u.id)).map((u) => <option key={u.id} value={u.id}>{u.name}</option>)}
          </SelectField>
          <p className="mt-2 text-[13px] text-muted">Their direct reports move, and anyone below those people stays with them.</p>
          <div className="mt-3 flex justify-end gap-2"><Button onClick={() => setMoving(null)}>Cancel</Button><Button variant="primary" busy={busy} onClick={move}>Move team</Button></div>
        </Modal>
      )}
    </Card>
  );
}

function UserModal({ user, people, onClose, onPassword }: { user: any | null; people: any[]; onClose: () => void; onPassword: (p: string) => void }) {
  const { data } = useApi('/projects');
  const [f, setF] = useState({ name: user?.name ?? '', email: user?.email ?? '', phone: user?.phone ?? '', role: user?.role ?? 'telecaller', project_ids: (user?.project_ids ?? []) as number[], languages: (user?.languages ?? []) as string[], team: user?.team ?? '', manager_id: String(user?.manager_id ?? '') });
  const { busy, run } = useAction();
  const managers = people.filter((p) => MANAGER_ROLES.includes(p.role) && p.status === 'active' && p.id !== user?.id);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const body = { ...f, manager_id: f.manager_id ? Number(f.manager_id) : null };
    const r = await run(() => (user ? api.put(`/users/${user.id}`, body) : api.post('/users', body)), user ? 'User updated' : undefined);
    if (r) { onClose(); if (r.temporaryPassword) onPassword(r.temporaryPassword); }
  };
  const toggle = (id: number) => setF((s) => ({ ...s, project_ids: s.project_ids.includes(id) ? s.project_ids.filter((x) => x !== id) : [...s.project_ids, id] }));
  return (
    <Modal title={user ? `Edit ${user.name}` : 'Add team member'} onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <TextField label="Full name" required value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} />
        <TextField label="Work email" type="email" required value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} />
        <TextField label="Phone" hint="Needed for office line calling." type="tel" value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} />
        <SelectField label="Role" value={f.role} onChange={(e) => setF({ ...f, role: e.target.value })}>
          {ROLES.map((r) => <option key={r} value={r}>{ROLE_LABELS[r]}</option>)}
        </SelectField>
        <SelectField label="Reports to" hint="Their manager sees their leads and gets their overdue alerts." value={f.manager_id} onChange={(e) => setF({ ...f, manager_id: e.target.value })}>
          <option value="">No manager</option>
          {managers.map((m) => <option key={m.id} value={m.id}>{m.name} ({ROLE_LABELS[m.role as keyof typeof ROLE_LABELS]})</option>)}
        </SelectField>
        <TextField label="Team" placeholder="e.g. West zone sales" value={f.team} onChange={(e) => setF({ ...f, team: e.target.value })} />
        <fieldset>
          <legend className="mb-1 text-[13px] font-medium">Languages</legend>
          <p className="mb-1 text-xs text-muted">Used to route WhatsApp leads. Leave blank if they speak all.</p>
          <div className="flex gap-4">{LANGUAGES.map((l) => (
            <label key={l.code} className="flex items-center gap-1.5 text-sm"><input type="checkbox" className="accent-[var(--brand)]" checked={f.languages.includes(l.code)} onChange={(e) => setF({ ...f, languages: e.target.checked ? [...f.languages, l.code] : f.languages.filter((x) => x !== l.code) })} />{l.label}</label>
          ))}</div>
        </fieldset>
        <fieldset>
          <legend className="mb-1 text-[13px] font-medium">Projects</legend>
          <p className="mb-1 text-xs text-muted">Site heads see only these. Telecallers receive new leads from these first.</p>
          {data?.projects.map((p: any) => (
            <label key={p.id} className="flex items-center gap-2 py-0.5 text-sm"><input type="checkbox" className="accent-[var(--brand)]" checked={f.project_ids.includes(p.id)} onChange={() => toggle(p.id)} />{p.name}</label>
          ))}
        </fieldset>
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>{user ? 'Save' : 'Create account'}</Button></div>
      </form>
    </Modal>
  );
}

const goalText = (g: any, v: number) => (g.unit === 'lakhs' ? `₹${v} L` : String(v));

function Targets() {
  const { data, reload } = useApi('/targets');
  const [onEdit, setOnEdit] = useState<any>(null);
  if (!data) return <Spinner />;
  return (
    <Card tone="gold">
      <CardHeader icon={<Crosshair size={16} />} tone="gold" title="Monthly targets" hint={data.can_edit ? 'Each role is measured on its own work. Target met averages each goal, capped at 100%.' : 'Only an admin can set targets.'} />
      {!data.people.length && <Empty art="people" title="Nobody to show" />}
      <ul className="divide-y divide-line">
        {data.people.map((p: any) => (
          <PersonRow key={p.id} u={p} className="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-3 pr-8 text-sm">
            <Avatar name={p.name} size="sm" />
            <span className="min-w-40 flex-1"><span className="font-medium text-ink">{p.name}</span><span className="block text-xs text-muted">{ROLE_LABELS[p.role as Role]}</span>
              {p.score != null && <span className="mt-1.5 block max-w-56"><Progress size="sm" label={`${p.name} target met`} value={Math.min(100, p.score)} tone={p.score >= 100 ? 'ok' : p.score >= 60 ? 'brand' : 'danger'} /></span>}
            </span>
            {p.goals.map((g: any) => <span key={g.key} className="tabular-nums">{g.label} {goalText(g, g.actual)}/{g.target ? goalText(g, g.target) : '—'}</span>)}
            <Badge tone={p.score == null ? 'neutral' : p.score >= 100 ? 'green' : p.score >= 60 ? 'brand' : 'red'}>{p.score == null ? 'No target' : `${p.score}% met`}</Badge>
            {data.can_edit && <Button size="sm" onClick={() => setOnEdit(p)}>Set target</Button>}
          </PersonRow>
        ))}
      </ul>
      {onEdit && <TargetModal person={onEdit} onClose={() => { setOnEdit(null); void reload(); }} />}
    </Card>
  );
}

function TargetModal({ person, onClose }: { person: any; onClose: () => void }) {
  const [f, setF] = useState<Record<string, string>>(Object.fromEntries(person.goals.map((g: any) => [g.key, g.target ? String(g.target) : ''])));
  const { busy, run } = useAction();
  const save = async () => {
    const goals = Object.fromEntries(person.goals.map((g: any) => [g.key, Number(f[g.key]) || 0]));
    if (await run(() => api.put(`/users/${person.id}/target`, { goals }), 'Target saved')) onClose();
  };
  return (
    <Modal title={`${person.name}: target for this month`} onClose={onClose}>
      <p className="mb-3 text-[13px] text-muted">{ROLE_LABELS[person.role as Role]} goals. Leave a goal empty to skip it.</p>
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
        {person.goals.map((g: any) => (
          <TextField key={g.key} label={g.unit === 'lakhs' ? `${g.label} (₹ Lakhs)` : g.label} type="number" min="0" step={g.unit === 'lakhs' ? '0.01' : '1'}
            value={f[g.key]} onChange={(e) => setF({ ...f, [g.key]: e.target.value })} />
        ))}
      </div>
      <div className="mt-3 flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} onClick={save}>Save</Button></div>
    </Modal>
  );
}

export default function Team() {
  const { user: me } = useAuth();
  const { data, error, loading, reload } = useApi('/users');
  const [editing, setEditing] = useState<any | 'new' | null>(null);
  const [password, setPassword] = useState('');
  const [tab, setTab] = useState<'People' | 'Structure' | 'Permissions' | 'Targets'>('People');
  const [permsFor, setPermsFor] = useState<any>(null);
  const { run } = useAction();
  const { f, set, clear, activeCount } = useFilters(['q', 'role', 'status', 'team'] as const);
  if (loading) return <Spinner />;
  if (error || !data) return <Page><ErrorNote>{error}</ErrorNote></Page>;
  const people = filterRows<any>(data.users, f, {
    search: (u) => [u.name, u.email, u.phone],
    match: { role: (u) => u.role, status: (u) => u.status, team: (u) => u.team },
  });
  const inStatus = (s: string) => data.users.filter((u: any) => u.status === s).length;
  const neverSignedIn = data.users.filter((u: any) => !u.last_login_at).length;
  const noManager = data.users.filter((u: any) => u.role !== 'admin' && !u.manager_id).length;

  const setStatus = async (u: any, status: string) => {
    await run(() => api.post(`/users/${u.id}/status`, { status }), status === 'paused' ? `${u.name} can no longer sign in` : `${u.name} restored`);
    void reload();
  };
  const reset2fa = async (u: any) => {
    if (confirm(`Reset two-factor login for ${u.name}? Do this only if you have confirmed who they are.`)) {
      await run(() => api.post(`/users/${u.id}/reset-2fa`), 'Two-factor login reset');
    }
  };
  const reset = async (u: any) => {
    if (!confirm(`Reset the password for ${u.name}?`)) return;
    const r = await run(() => api.post(`/users/${u.id}/reset-password`));
    if (r) setPassword(r.temporaryPassword);
  };

  return (
    <Page>
      <PageHeader band icon={<Users size={22} />} title="Team" subtitle="Each person has a separate login. Pausing someone signs them out at once."
        actions={<Button variant="primary" onClick={() => setEditing('new')}><Plus size={16} />Add team member</Button>} />
      <div className="mb-4 grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Stat label="Active" value={inStatus('active')} tone="ok" icon={<Users size={16} />} active={tab === 'People' && f.status === 'active'} onClick={() => { setTab('People'); set({ status: f.status === 'active' ? '' : 'active' }); }} />
        <Stat label="Paused" value={inStatus('paused')} tone={inStatus('paused') ? 'warn' : 'muted'} icon={<Pause size={16} />} active={tab === 'People' && f.status === 'paused'} onClick={() => { setTab('People'); set({ status: f.status === 'paused' ? '' : 'paused' }); }} />
        <Stat label="Never signed in" value={neverSignedIn} tone="info" icon={<KeyRound size={16} />} hint={neverSignedIn ? 'Share their temporary password' : undefined} />
        <Stat label="No manager" value={noManager} tone={noManager ? 'violet' : 'muted'} icon={<ListChecks size={16} />} hint={noManager ? 'Set who they report to' : undefined} />
      </div>
      <div className="mb-4"><Tabs label="Team sections" value={tab} onChange={setTab} tabs={(['People', 'Structure', 'Permissions', 'Targets'] as const).map((t) => ({ value: t, label: t }))} /></div>
      {tab === 'Structure' && <Structure users={data.users} onEdit={setEditing} reload={reload} />}
      {tab === 'Permissions' && <RolePermissions />}
      {tab === 'Targets' && <Targets />}
      {tab === 'People' && <CountTabs label="Status" value={f.status} onChange={(status) => set({ status })} tabs={[{ value: '', label: 'All', count: data.users.length }, { value: 'active', label: 'Active', count: inStatus('active') }, { value: 'paused', label: 'Paused', count: inStatus('paused') }]} />}
      {tab === 'People' && (
        <FilterBar search={<SearchBox placeholder="Search name, email or phone" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={clear} shown={people.length} total={data.users.length} noun="people">
          <FilterPill label="Role" value={f.role} options={ROLES.map((r) => ({ value: r, label: ROLE_LABELS[r] }))} onChange={(role) => set({ role })} />
          <FilterPill label="Team" value={f.team} options={optionsFrom<any>(data.users, (u) => u.team)} onChange={(team) => set({ team })} />
        </FilterBar>
      )}
      {tab === 'People' && <Card>
        {!people.length && <Empty art="people" title="Nobody matches these filters">Change or clear the filters.</Empty>}
        <ul className="divide-y divide-line">
          {people.map((u: any) => (
            <PersonRow key={u.id} u={u} className="flex items-center gap-x-3 gap-y-2 px-4 py-2.5 pr-8 max-sm:flex-wrap">
              <div className="flex min-h-11 min-w-0 flex-1 items-center gap-3 max-sm:basis-full">
                <Avatar name={u.name} />
                <span className="min-w-0 flex-1">
                  <span className="block font-medium text-ink">{u.name}{u.id === me!.id && <span className="ml-1.5 text-xs font-normal text-muted">you</span>}</span>
                  <span className="block truncate text-[13px] text-muted">{u.manager_name ? `Reports to ${u.manager_name}` : u.email} · last login {u.last_login_at ? dateTime(u.last_login_at) : 'never'}</span>
                </span>
              </div>
              <Badge tone={u.role === 'admin' ? 'violet' : 'info'}>{ROLE_LABELS[u.role as keyof typeof ROLE_LABELS]}</Badge>
              {u.status === 'paused' && <Badge tone="red">Paused</Badge>}
              <span className="ml-auto flex items-center gap-1.5">
                <Button size="sm" onClick={() => setEditing(u)}><Pencil size={13} />Edit</Button>
                <Menu label={`More for ${u.name}`} items={[
                  { label: 'Reset password', icon: <KeyRound size={15} />, onClick: () => reset(u) },
                  ...(u.id !== me!.id ? [{ label: 'Reset 2FA', icon: <ShieldOff size={15} />, onClick: () => reset2fa(u) }] : []),
                  ...(u.role !== 'admin' ? [{ label: 'Permissions', icon: <ShieldCheck size={15} />, onClick: () => setPermsFor(u) }] : []),
                  { label: 'Follow-ups', icon: <ListChecks size={15} />, to: `/followups?owner=${u.id}` },
                  { label: 'Performance', icon: <Gauge size={15} />, to: `/performance?owner=${u.id}` },
                  ...(u.id !== me!.id ? [{ label: u.status === 'active' ? 'Pause' : 'Restore', icon: u.status === 'active' ? <Pause size={15} /> : <Play size={15} />, danger: u.status === 'active', onClick: () => setStatus(u, u.status === 'active' ? 'paused' : 'active') }] : []),
                ]} />
              </span>
            </PersonRow>
          ))}
        </ul>
      </Card>}
      {permsFor && <UserPermissions user={permsFor} onClose={() => setPermsFor(null)} />}
      {editing && <UserModal user={editing === 'new' ? null : editing} people={data.users} onClose={() => { setEditing(null); void reload(); }} onPassword={setPassword} />}
      {password && <PasswordModal value={password} onClose={() => setPassword('')} />}
    </Page>
  );
}
