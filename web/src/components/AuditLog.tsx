import { ShieldAlert } from 'lucide-react';
import { Link } from 'react-router-dom';
import { Card, Chip, Empty, ErrorNote, Skeleton, cx } from './ui.tsx';
import { DatePill, FilterBar, FilterPill, SearchBox, dateBounds, useFilters } from './Filters.tsx';
import { useCanOpen } from './Layout.tsx';
import { useApi } from '../lib/api.ts';
import { dateTime, timeOnly } from '../lib/format.ts';

/** Plain sentences for the actions the server records. Anything not listed is shown in readable words. */
const SENTENCES: Record<string, string> = {
  'call.recording_played': 'played a call recording',
  'call.dial': 'placed a call from the office line',
  'call.link': 'linked a call to a lead',
  'call.unlink': 'took a call off a lead',
  'call.note': 'added a note to a call',
  'recording.flag': 'flagged a recording',
  'recording.unflag': 'removed a flag from a recording',
  'recording.delete': 'deleted a recording',
  'recording.delete_parked': 'deleted a parked recording',
  'recording.transcript_read': 'read a call transcript',
  'permissions.role': 'changed what a role can do',
  'permissions.user': 'changed what one person can do',
  'lead.view': 'opened a lead',
  'lead.delete': 'deleted a lead',
  'lead.erase': 'erased a lead for good',
  'lead.export': 'exported leads',
  'lead.import': 'imported leads',
  'lead.reassign': 'reassigned a lead',
  'lead.merge': 'merged two leads',
  'lead.restore': 'restored a deleted lead',
  'lead.do_not_contact': 'changed the do-not-contact setting on a lead',
  'kyc.view': 'looked at KYC details',
  'kyc.update': 'updated KYC details',
  'document.view': 'opened a document',
  'document.upload': 'uploaded a document',
  'costsheet.view': 'opened a cost sheet',
  'conversation.view': 'read a WhatsApp chat in Monitor',
  'user.create': 'added a team member',
  'user.update': 'changed a team member',
  'user.reset_password': 'reset a password',
  'auth.password_changed': 'changed their password',
  'auth.failed': 'had a failed sign-in',
  'callsync.login': 'signed in on a phone for call sync',
  'callsync.login_failed': 'had a failed phone sign-in for call sync',
  'callsync.login_refused': 'was refused a phone sign-in for call sync',
  'callsync.device_disabled': 'turned off a company phone',
  'callsync.device_enabled': 'turned on a company phone',
  'callsync.device_reassigned': 'gave a company phone to someone else',
  'callsync.device_unlinked': 'unlinked a company phone',
  'backup.download': 'downloaded a backup',
  'report.export': 'exported a report',
  'booking.cancel': 'cancelled a booking',
  'payment.record': 'recorded a payment',
  'settings.update': 'changed a setting',
  'settings.features': 'changed the feature switches',
  'ai.converse': 'asked the AI assistant',
  'ai.settings': 'changed the AI settings',
  'ai.voice_settings': 'changed the AI voice settings',
  'ai.action.requested': 'asked for approval of an AI change',
  'ai.action.approved': 'approved an AI change',
  'ai.action.rejected': 'rejected an AI change',
  'ai.audit.view_conversation': 'opened an AI chat in AI Audit',
  'ai.audit.export': 'downloaded an AI Audit file',
  'ai.audit.purge': 'removed old AI logs',
};

/** AI commands and runs: 'ai.command.publish', 'ai.job.start' and so on, in plain words. */
const AI_COMMAND_WORDS: Record<string, string> = {
  create: 'created a custom AI command', save: 'changed a custom AI command', update: 'changed a custom AI command', publish: 'made a custom AI command live',
  disable: 'switched off a custom AI command', enable: 'switched on a custom AI command', delete: 'deleted a custom AI command', test: 'tested a custom AI command',
};
const AI_JOB_WORDS: Record<string, string> = {
  start: 'started a custom AI command', cancel: 'asked to stop a custom AI command', done: 'finished a custom AI command',
  failed: 'had a custom AI command fail', cancelled: 'stopped a custom AI command',
};
const sentence = (action: string): string | undefined => {
  if (SENTENCES[action]) return SENTENCES[action];
  // A change the AI prepared and the employee confirmed: 'ai.action.<tool>'.
  if (action.startsWith('ai.action.')) return 'made a change through the AI assistant';
  const m = /^ai\.(command|job)\.(.+)$/.exec(action);
  if (!m) return undefined;
  return m[1] === 'command' ? AI_COMMAND_WORDS[m[2]] ?? 'changed a custom AI command' : AI_JOB_WORDS[m[2]] ?? 'ran a custom AI command';
};

const humanize = (action: string) => action.replace(/[._]/g, ' ');
/** Plain words for an audit action, e.g. 'changed a custom AI command'. */
export const actionSentence = (action: string) => sentence(action) ?? humanize(action);
const AREAS: Record<string, string> = { call: 'Calls', recording: 'Recordings', permissions: 'Permissions', lead: 'Leads', kyc: 'KYC', document: 'Documents', user: 'Team', auth: 'Sign-in', callsync: 'Phones', backup: 'Backups', report: 'Reports', booking: 'Bookings', payment: 'Payments', settings: 'Settings', erase: 'Erased data', ai: 'AI' };
export const areaLabel = (g: string) => AREAS[g] ?? g.charAt(0).toUpperCase() + g.slice(1);

/** Actions that deserve a second look: private recordings, permissions, deleted data, new devices, exports and failed sign-ins. */
const SENSITIVE = /^(call\.recording_played|recording\.|permissions\.|lead\.(delete|erase|export)|erase\.|kyc\.view|callsync\.(login|device_)|backup\.|report\.export|auth\.failed|user\.reset_password|ai\.audit\.(view_conversation|export))/;
export const isSensitive = (action: string) => SENSITIVE.test(action);

const dayOf = (s: string) => dateTime(s).split(',')[0];

/** The admin audit log. Read only: it only ever asks the server for entries. */
export function AuditLog() {
  const { f, set, clear, activeCount } = useFilters(['q', 'actor', 'group', 'date', 'from', 'to', 'flag'] as const, { prefix: 'audit_' });
  const canOpen = useCanOpen();
  const query = new URLSearchParams();
  for (const k of ['q', 'actor', 'group'] as const) if (f[k]) query.set(k, f[k]);
  const bounds = dateBounds(f.date, f.from, f.to);
  if (bounds.from) query.set('created_from', bounds.from);
  if (bounds.to) query.set('created_to', bounds.to);
  const { data, error, reload } = useApi(`/audit?${query}`);
  const { data: directory } = useApi('/directory');
  if (error) return <ErrorNote onRetry={reload}>{error}</ErrorNote>;
  if (!data) return <Skeleton kind="list" rows={6} />;

  const entries: any[] = f.flag ? data.entries.filter((e: any) => isSensitive(e.action)) : data.entries;
  const target = (e: any): { to?: string; label: string } | null => {
    if (!e.entity_id) return null;
    if (e.entity === 'lead' && canOpen(`/leads/${e.entity_id}`)) return { to: `/leads/${e.entity_id}`, label: `Lead ${e.entity_id}` };
    if (e.entity === 'user' && canOpen('/performance')) return { to: `/performance?owner=${e.entity_id}`, label: `Person ${e.entity_id}` };
    return { label: `${humanize(e.entity)} ${e.entity_id}` };
  };

  let lastDay = '';
  return (
    <>
      <FilterBar search={<SearchBox placeholder="Search actions and details" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={clear} shown={entries.length} noun="entries"
        trailing={<Chip pressed={Boolean(f.flag)} icon={<ShieldAlert size={14} />} onClick={() => set({ flag: f.flag ? '' : '1' })}>Sensitive only</Chip>}>
        <DatePill preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
        <FilterPill label="Who" value={f.actor} options={directory?.users.map((u: any) => ({ value: String(u.id), label: u.name })) ?? []} onChange={(actor) => set({ actor })} />
        <FilterPill label="Kind of action" value={f.group} options={data.groups.map((g: string) => ({ value: g, label: areaLabel(g) }))} onChange={(group) => set({ group })} />
      </FilterBar>
      <Card>
        {entries.length === 0 ? (
          <Empty title="No entries" art="search">{activeCount ? 'Nothing matches these filters.' : 'Nothing has been recorded yet.'}</Empty>
        ) : (
          <ul className="divide-y divide-line">
            {entries.map((e: any, i: number) => {
              const day = dayOf(e.created_at);
              const header = day !== lastDay;
              lastDay = day;
              const t = target(e);
              const sensitive = isSensitive(e.action);
              return (
                <li key={e.id}>
                  {header && <p className="border-b border-line bg-surface-2 px-4 py-1 text-xs font-semibold text-muted">{day}</p>}
                  <div className={cx('page-in flex flex-wrap items-start gap-x-3 gap-y-0.5 px-4 py-2.5 text-sm', sensitive && 'bg-warn-soft/40')} style={{ animationDelay: `${Math.min(i, 8) * 25}ms` }}>
                    <span className="w-16 shrink-0 text-xs whitespace-nowrap text-muted tabular-nums">{timeOnly(e.created_at)}</span>
                    <div className="min-w-0 flex-1">
                      <p className="break-words text-ink">
                        <b className="font-medium">{e.actor ?? 'The system'}</b> {sentence(e.action) ?? humanize(e.action)}
                        {t && (t.to ? <> · <Link to={t.to} className="text-brand-ink underline-offset-2 hover:underline">{t.label}</Link></> : <span className="text-muted"> · {t.label}</span>)}
                      </p>
                      {e.detail && <p className="text-[13px] break-words text-muted">{e.detail}</p>}
                    </div>
                    {sensitive && <span className="inline-flex items-center gap-1 rounded-full bg-warn-soft px-2 py-0.5 text-xs font-medium text-warn-ink"><ShieldAlert size={12} />Sensitive</span>}
                  </div>
                </li>
              );
            })}
          </ul>
        )}
        {data.entries.length >= 500 && <p className="border-t border-line px-4 py-2 text-xs text-muted">Showing the latest 500 entries. Narrow the dates or search to see older ones.</p>}
      </Card>
    </>
  );
}
