import { Search } from 'lucide-react';
import { Fragment, useEffect, useState } from 'react';
import { ACTIONS, DATA_SCOPES, PERMISSION_GROUPS, PERMISSIONS, ROLES, ROLE_LABELS, type Action, type Role } from '../../../shared/domain.ts';
import { Badge, Button, Card, ErrorNote, Input, Modal, Notice, SelectField, Spinner, cx, useAction } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';

/** Every permission, by role. A person can then differ from their role. */
export function RolePermissions() {
  const { data, error, reload } = useApi('/permissions');
  const { run } = useAction();
  const [q, setQ] = useState('');
  if (error) return <ErrorNote>{error}</ErrorNote>;
  if (!data) return <Spinner />;
  const roles = ROLES.filter((r) => r !== 'admin');
  const toggle = async (role: Role, action: Action, on: boolean) => {
    const actions = on ? [...data.roles[role], action] : data.roles[role].filter((a: Action) => a !== action);
    await run(() => api.put(`/permissions/role/${role}`, { actions }));
    void reload();
  };
  const needle = q.trim().toLowerCase();
  const groups = PERMISSION_GROUPS.map((g) => ({ ...g, items: g.items.filter(([, label]) => !needle || label.toLowerCase().includes(needle) || g.group.toLowerCase().includes(needle)) })).filter((g) => g.items.length);
  return (
    <Card tone="violet" className="overflow-x-auto">
      <div className="flex flex-wrap items-center gap-2 border-b border-line px-4 py-3">
        <div className="relative min-w-52 flex-1 sm:max-w-xs">
          <Search size={15} className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-muted" aria-hidden="true" />
          <Input aria-label="Search permissions" placeholder="Search permissions" className="pl-9" value={q} onChange={(e) => setQ(e.target.value)} />
        </div>
        <p className="text-[13px] text-muted">The number under each role is how many permissions it has.</p>
      </div>
      <table className="w-full min-w-[44rem] text-sm">
        <thead className="sticky top-0 bg-surface">
          <tr className="border-b border-line text-left text-[13px] text-muted">
            <th className="sticky left-0 z-[1] bg-surface px-4 py-2 font-medium">Permission</th>
            {roles.map((r) => <th key={r} className="px-2 py-2 text-center font-medium"><span className="block">{ROLE_LABELS[r]}</span><span className="mt-0.5 inline-block"><Badge tone="brand" dot={false}>{data.roles[r].length} on</Badge></span></th>)}
          </tr>
        </thead>
        <tbody>
          {!groups.length && <tr><td colSpan={roles.length + 1} className="px-4 py-8 text-center text-muted">No permission matches "{q}".</td></tr>}
          {groups.map((g) => (
            <Fragment key={g.group}>
              <tr><td colSpan={roles.length + 1} className="bg-brand-soft/60 px-4 py-1.5 text-[13px] font-semibold text-brand-ink">{g.group}</td></tr>
              {g.items.map(([action, label]) => (
                <tr key={action} className="border-b border-line hover:bg-surface-2">
                  <td className="sticky left-0 z-[1] bg-surface px-4 py-1.5">{label}</td>
                  {roles.map((r) => (
                    <td key={r} className="px-2 py-1.5 text-center">
                      <input type="checkbox" aria-label={`${label} for ${ROLE_LABELS[r]}`} className="size-4 accent-[var(--brand)]"
                        checked={data.roles[r].includes(action)} onChange={(e) => toggle(r, action, e.target.checked)} />
                    </td>
                  ))}
                </tr>
              ))}
            </Fragment>
          ))}
        </tbody>
      </table>
      <p className="px-4 py-2 text-xs text-muted">Admins always keep every permission, so nobody can be locked out. Changes apply immediately.</p>
    </Card>
  );
}

type Choice = 'role' | 'allow' | 'deny';

export function UserPermissions({ user, onClose }: { user: any; onClose: () => void }) {
  const { data } = useApi(`/users/${user.id}/permissions`);
  const { data: roles } = useApi('/permissions');
  const [choices, setChoices] = useState<Record<string, Choice>>({});
  const [scope, setScope] = useState('');
  const { busy, run } = useAction();

  useEffect(() => {
    if (!data) return;
    setScope(data.data_scope);
    setChoices(Object.fromEntries(data.overrides.map((o: any) => [o.action, o.allowed ? 'allow' : 'deny'])));
  }, [data]);

  const save = async () => {
    const pick = (c: Choice) => ACTIONS.filter((a) => choices[a] === c);
    if (await run(() => api.put(`/users/${user.id}/permissions`, { allow: pick('allow'), deny: pick('deny'), data_scope: scope }), 'Permissions saved')) onClose();
  };
  const fromRole: Action[] = roles?.roles[user.role] ?? PERMISSIONS[user.role as Role];
  return (
    <Modal title={`Permissions for ${user.name}`} onClose={onClose} wide>
      {!data ? <Spinner /> : user.role === 'admin' ? <Notice>Admins always keep every permission.</Notice> : (
        <div className="space-y-3">
          <SelectField label="Which leads can they see?" value={scope} onChange={(e) => setScope(e.target.value)}>
            {DATA_SCOPES.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}
          </SelectField>
          {PERMISSION_GROUPS.map((g) => (
            <fieldset key={g.group}>
              <legend className="mb-1 border-l-[3px] border-brand pl-2 text-[13px] font-semibold text-ink">{g.group}</legend>
              <div className="grid gap-1 sm:grid-cols-2">
                {g.items.map(([action, label]) => (
                  <label key={action} className={cx('flex min-h-10 items-center justify-between gap-2 rounded-lg border px-2.5 py-1 text-[13px]', (choices[action] ?? 'role') === 'allow' ? 'border-ok/40 bg-ok-soft' : (choices[action] ?? 'role') === 'deny' ? 'border-danger/40 bg-danger-soft' : 'border-line')}>
                    <span>{label}</span>
                    <select aria-label={label} className="h-8 rounded border border-line bg-surface text-xs text-ink" value={choices[action] ?? 'role'}
                      onChange={(e) => setChoices({ ...choices, [action]: e.target.value as Choice })}>
                      <option value="role">Role ({fromRole.includes(action) ? 'yes' : 'no'})</option>
                      <option value="allow">Allow</option>
                      <option value="deny">Block</option>
                    </select>
                  </label>
                ))}
              </div>
            </fieldset>
          ))}
          <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} onClick={save}>Save</Button></div>
        </div>
      )}
    </Modal>
  );
}
