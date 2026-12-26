import { useEffect } from 'react';
import { useApi } from '../../lib/api.ts';
import { ErrorNote, Skeleton } from '../ui.tsx';
import { MainPicker, PersonPicker, type Pick } from './PersonPicker.tsx';
import type { PeopleOptions } from './types.ts';

interface RuleProject { user_id: number; project_id: number | null; is_main: boolean }

/** The people of a routing rule that gives each new lead to several of them at once. */
export default function RulePeople({ mode, max, userIds, projects, onChange }: {
  mode: string; max: number; userIds: number[]; projects: RuleProject[]; onChange: (userIds: number[], projects: RuleProject[]) => void;
}) {
  const { data, error, reload } = useApi<PeopleOptions>('/shared-leads/people-options');
  // Only telecallers and closing managers can share a lead. Anyone else ticked for the older ways is taken off.
  const allowed = data ? userIds.filter((id) => data.people.some((p) => p.id === id)) : userIds;
  useEffect(() => { if (data && allowed.length !== userIds.length) onChange(allowed, projects); }, [data, mode]); // eslint-disable-line react-hooks/exhaustive-deps
  if (error && !data) return <ErrorNote onRetry={reload}>{error}</ErrorNote>;
  if (!data) return <Skeleton kind="list" rows={3} />;
  if (mode === 'on_duty') {
    return (
      <div className="rounded-2xl bg-surface-2 px-4 py-3">
        <p className="text-sm text-ink">Every new lead goes to all telecallers on duty at that moment, at most {max}.</p>
        <p className="text-[13px] text-muted"><span className="num font-semibold text-ink">{data.on_duty_count}</span> on duty now. Each works on a project they are assigned to. Callers will not see each other.</p>
      </div>
    );
  }
  const main = projects.find((p) => p.is_main && allowed.includes(p.user_id))?.user_id ?? null;
  const picks: Pick[] = allowed.map((id) => ({ user_id: id, project_id: projects.find((p) => p.user_id === id)?.project_id ?? null }));
  const save = (next: Pick[], mainId: number | null) => onChange(next.map((p) => p.user_id), next.map((p) => ({ ...p, is_main: p.user_id === mainId })));
  return (
    <div className="space-y-3">
      <p className="text-[13px] text-muted">Each new lead goes to everyone ticked{picks.length > max ? `, at most ${max}, people on duty first` : ''}. Callers will not see each other.</p>
      <PersonPicker people={data.people} picks={picks} onChange={(next) => save(next, main)} autoLabel="Their own project" />
      {picks.length > 1 && <MainPicker people={data.people} picks={picks} value={main} onChange={(id) => save(picks, id)} auto="Take turns" />}
    </div>
  );
}
