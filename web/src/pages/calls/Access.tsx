// The Access tab: which roles may listen to recordings, download them, manage them and see this section.
// The server saves each switch in the role's permission set and writes it to the audit log.
import { Link } from 'react-router-dom';
import { ROLE_LABELS, type Role } from '../../../../shared/domain.ts';
import { Badge, Card, CardHeader, Empty, useAction } from '../../components/ui.tsx';
import { api, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { ListLoading, LoadError, Toggle } from './shared.tsx';

type Switch = 'listen' | 'download' | 'manage' | 'monitor';
interface RoleRow extends Record<Switch, boolean> { role: string; label: string; locked: boolean }
interface PersonRow extends Record<Switch, boolean> { user_id: number; name: string; role: string }

const SWITCHES: [Switch, string, string][] = [
  ['listen', 'Listen', 'Play recordings and read transcripts, only on leads they can see'],
  ['download', 'Download', 'Save recording files to their own device. Works only together with Listen'],
  ['manage', 'Manage', 'Review unmatched calls, manage phones, remove flags and delete recordings'],
  ['monitor', 'See this section', "See call counts, talk time, the call list and phones for their own team"],
];

/** Who may delete calls, recordings, phones and AI results. Admins only until an admin switches it on for a role. */
function DeleteAccess() {
  const { user, refresh } = useAuth();
  const { data, error, loading, reload } = useApi<{ roles: { role: string; label: string; delete: boolean; locked: boolean }[] }>('/call-delete-access');
  const { busy, run } = useAction();
  if (loading && !data) return <Card className="mt-3"><ListLoading rows={2} /></Card>;
  if (error || !data) return <Card className="mt-3"><LoadError error={error} onRetry={() => void reload()} /></Card>;
  return (
    <Card className="mt-3">
      <CardHeader title="Who can delete" hint="Deleted calls, recordings, phones and AI results stay in the Trash for 30 days, and every delete is written to the audit log" />
      <ul className="divide-y divide-line">
        {data.roles.map((r) => {
          const own = user?.role !== 'admin' && user?.role === r.role;
          return (
            <li key={r.role} className="flex items-center justify-between gap-3 px-4 py-2.5">
              <span className="min-w-0 text-sm"><span className="font-medium text-ink">{r.label}</span>{r.locked && <span className="block text-[13px] text-muted">Admins always have everything.</span>}</span>
              <label className="flex items-center gap-2 text-sm text-body">
                <Toggle checked={r.delete} disabled={r.locked || own || busy} label={`Delete for ${r.label}`}
                  onChange={(next) => void run(() => api.put(`/call-delete-access/role/${r.role}`, { delete: next }), `Delete switched ${next ? 'on' : 'off'} for ${r.label}.`).then((ok) => { if (ok) { void reload(); void refresh(); } })} />
                <span>Delete</span>
              </label>
            </li>
          );
        })}
      </ul>
    </Card>
  );
}

export function AccessTab() {
  const { user, refresh } = useAuth();
  const { data, error, loading, reload } = useApi<{ roles: RoleRow[]; people: PersonRow[] }>('/call-access');
  const { busy, run } = useAction();

  const flip = async (row: RoleRow, key: Switch, next: boolean) => {
    const word = SWITCHES.find(([k]) => k === key)![1];
    const ok = await run(() => api.put(`/call-access/role/${row.role}`, { [key]: next }), `${word} switched ${next ? 'on' : 'off'} for ${row.label}.`);
    if (ok) {
      void reload();
      void refresh(); // This person's own access may have changed with their role.
    }
  };

  if (loading && !data) return <Card><ListLoading /></Card>;
  if (error || !data) return <Card><LoadError error={error} onRetry={() => void reload()} /></Card>;
  return (
    <>
      <Card>
        <CardHeader title="Who can listen and download" hint="Set by role. Each change is saved at once and written to the audit log." />
        <dl className="grid gap-x-6 gap-y-1 border-b border-line px-4 pb-3 text-[13px] sm:grid-cols-2">
          {SWITCHES.map(([key, label, help]) => <div key={key}><dt className="inline font-medium text-ink">{label}: </dt><dd className="inline text-muted">{help}.</dd></div>)}
        </dl>
        <ul className="divide-y divide-line">
          {data.roles.map((r) => {
            const own = user?.role !== 'admin' && user?.role === r.role;
            return (
              <li key={r.role} className="grid items-center gap-x-4 gap-y-2 px-4 py-3 md:grid-cols-[minmax(0,14rem)_1fr]">
                <div className="min-w-0">
                  <p className="font-medium text-ink">{r.label}</p>
                  {r.locked && <p className="text-[13px] text-muted">Admins always have everything.</p>}
                  {own && <p className="text-[13px] text-muted">This is your own role. Only an admin can change it.</p>}
                  {!r.locked && r.download && !r.listen && <p className="text-[13px] text-amber-800 dark:text-amber-300">Download is on but Listen is off, so downloads will not work.</p>}
                </div>
                <div className="grid grid-cols-2 gap-x-4 gap-y-2 sm:grid-cols-4">
                  {SWITCHES.map(([key, label]) => (
                    <label key={key} className="flex items-center gap-2 text-sm text-body">
                      <Toggle checked={r[key]} disabled={r.locked || own || busy} label={`${label} for ${r.label}`} onChange={(next) => void flip(r, key, next)} />
                      <span>{label}</span>
                    </label>
                  ))}
                </div>
              </li>
            );
          })}
        </ul>
      </Card>

      <DeleteAccess />

      <Card className="mt-3">
        <CardHeader title="People set differently from their role" hint="Access for one person is changed in Team, with the Permissions button beside their name" />
        {!data.people.length
          ? <Empty title="Nobody is set differently">Everyone follows their role's switches above. <Link className="font-medium text-brand-ink hover:underline" to="/team">Open Team</Link> to change one person.</Empty>
          : (
            <ul className="divide-y divide-line">
              {data.people.map((person) => (
                <li key={person.user_id} className="flex flex-wrap items-center justify-between gap-2 px-4 py-2.5 text-sm">
                  <span className="min-w-0">
                    <span className="font-medium text-ink">{person.name}</span>
                    <span className="block text-[13px] text-muted">{ROLE_LABELS[person.role as Role] ?? person.role}</span>
                  </span>
                  <span className="flex flex-wrap items-center gap-1.5">
                    {SWITCHES.map(([key, label]) => <Badge key={key} tone={person[key] ? 'green' : 'neutral'}>{label}: {person[key] ? 'yes' : 'no'}</Badge>)}
                    <Link className="ml-1 font-medium text-brand-ink hover:underline" to="/team">Change in Team</Link>
                  </span>
                </li>
              ))}
            </ul>
          )}
      </Card>
    </>
  );
}
