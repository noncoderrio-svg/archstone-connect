import { useEffect, useState } from 'react';
import { api, useApi } from '../../lib/api.ts';
import { Button, ErrorNote, Modal, Notice, Segmented, Skeleton, useAction, useToast } from '../ui.tsx';
import { MainPicker, PersonPicker, type Pick } from './PersonPicker.tsx';
import type { PeopleOptions } from './types.ts';

interface Result { shared: number[]; people: number[]; skipped: { lead_id: number; name: string; reason: string }[] }
const count = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

/**
 * Gives one or many leads to several people. `add` puts more people on a lead that is shared already.
 * The people chosen are never told about each other.
 */
export default function ShareDialog({ leadIds, name, ownerId, add, room, onClose, onDone }: {
  leadIds: number[]; name?: string; ownerId?: number | null; add?: boolean;
  /** Adding: how many more people fit. */
  room?: number;
  onClose: () => void; onDone: () => void;
}) {
  const one = leadIds.length === 1 ? leadIds[0] : null;
  const { data, error, reload } = useApi<PeopleOptions>(`/shared-leads/people-options${one ? `?lead_id=${one}` : ''}`);
  const [to, setTo] = useState<'selected' | 'on_duty'>('selected');
  const [picks, setPicks] = useState<Pick[]>([]);
  const [main, setMain] = useState<number | null>(null);
  const [result, setResult] = useState<Result | null>(null);
  const { busy, run } = useAction();
  const toast = useToast();

  // One lead that somebody has now: start with that person ticked, so they are not left out by mistake.
  useEffect(() => {
    const owner = !add && one ? data?.people.find((p) => p.id === ownerId) : undefined;
    if (owner) setPicks((cur) => (cur.length ? cur : [{ user_id: owner.id, project_id: owner.default_project_id }]));
  }, [data, ownerId, add, one]);

  const max = add ? room ?? 0 : data?.max_people ?? 0;
  const people = (data?.people ?? []).filter((p) => !add || !p.on_lead);
  const duty = data?.on_duty_count ?? 0;
  const least = add ? 1 : 2;
  const mainId = main && picks.some((p) => p.user_id === main) ? main : null;
  // Sharing replaces whoever has the lead now, unless they are one of the people chosen. Said before it happens.
  const owner = data?.people.find((p) => p.id === ownerId);
  const ownerStays = to === 'selected' ? picks.some((p) => p.user_id === ownerId) : owner?.role === 'telecaller' && owner.on_duty;
  const loses = add || (to === 'selected' ? !picks.length : duty < 2) ? ''
    : !one ? `Anyone who has one of these leads now and is ${to === 'selected' ? 'not ticked' : 'not one of them'} will lose it.`
    : ownerId && !ownerStays ? `${owner?.name ?? 'The person who has it now'} is ${to === 'selected' ? 'not ticked' : 'not one of them'} and will lose this lead.` : '';
  const ready = to === 'on_duty' ? duty > 1 : picks.length >= least;

  const save = async () => {
    const chosen = picks.map((p) => ({ user_id: p.user_id, ...(p.project_id ? { project_id: p.project_id } : {}) }));
    if (add) {
      if (await run(() => api.post(`/leads/${one}/people`, { people: chosen }), `${count(chosen.length, 'person', 'people')} added`)) onDone();
      return;
    }
    const r = await run(() => api.post<Result>('/leads/share', { lead_ids: leadIds, to, ...(to === 'selected' ? { people: chosen, ...(mainId ? { main_user_id: mainId } : {}) } : {}) }));
    if (!r) return;
    if (r.skipped.length) { setResult(r); return; }
    toast(`${one ? 'Lead' : count(r.shared.length, 'lead')} shared with ${count(r.people.length, 'person', 'people')}`);
    onDone();
  };

  if (result) {
    return (
      <Modal title={result.shared.length ? `${count(result.shared.length, 'lead')} shared` : 'Nothing was shared'} onClose={onDone} footer={<Button variant="primary" onClick={onDone}>Done</Button>}>
        <p className="text-sm text-muted">{count(result.skipped.length, 'lead')} left as before:</p>
        <ul className="mt-2 divide-y divide-line rounded-2xl border border-line">
          {result.skipped.map((s) => <li key={s.lead_id} className="px-3 py-2.5"><p className="text-[15px] font-semibold text-ink">{s.name}</p><p className="text-[13px] text-muted">{s.reason}</p></li>)}
        </ul>
      </Modal>
    );
  }

  return (
    <Modal wide title={add ? 'Add people' : one ? `Share ${name ?? 'this lead'}` : `Share ${leadIds.length} leads`} onClose={onClose}
      footer={data && <>
        <p className="mr-auto text-[13px] text-muted">{to === 'selected' && <><span className="num mr-1 text-lg font-bold text-ink">{picks.length}</span>of {max}{!add && picks.length < 2 ? ', choose at least 2' : ''}</>}</p>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="primary" busy={busy} disabled={!ready} onClick={save}>{add ? 'Add' : 'Share'}</Button>
      </>}>
      <p className="mb-3 text-sm text-muted">Each person works on their own project and sees only their own work. Callers will not see each other.</p>
      {error && !data && <ErrorNote onRetry={reload}>{error}</ErrorNote>}
      {!data && !error && <Skeleton kind="list" rows={4} />}
      {data && (
        <div className="space-y-3">
          {!add && (
            <Segmented label="Who gets it" value={to} onChange={setTo} options={[{ value: 'selected', label: 'Choose people' }, { value: 'on_duty', label: 'Telecallers on duty', count: duty }]} />
          )}
          {to === 'on_duty' ? (
            <div className="rounded-2xl bg-surface-2 px-4 py-4">
              <p className="num text-3xl leading-tight font-bold text-ink">{Math.min(duty, max)}</p>
              <p className="text-sm text-body">{duty === 0 ? 'No telecaller is on duty now. Choose people instead.'
                : duty === 1 ? 'Only one telecaller is on duty, and sharing needs two. Choose people instead.'
                : duty > max ? `${duty} telecallers are on duty. The ${max} who waited longest get ${one ? 'it' : 'these leads'}.`
                : `telecallers are on duty and get ${one ? 'it' : 'these leads'}.`}</p>
              {duty > 1 && <p className="mt-1 text-[13px] text-muted">Each on a project they are assigned to.</p>}
            </div>
          ) : (
            <>
              <PersonPicker people={people} picks={picks} onChange={setPicks} max={max} autoLabel={one ? 'No project yet' : 'Their own project'} startWithDefault={Boolean(one)} />
              {!add && picks.length > 1 && <MainPicker people={data.people} picks={picks} value={mainId} onChange={setMain} auto={one ? 'Keep the person who has it now' : 'Keep who has each lead now'} />}
            </>
          )}
          {loses && <Notice>{loses}</Notice>}
        </div>
      )}
    </Modal>
  );
}
