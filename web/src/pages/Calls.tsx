// Calls and Recordings: the admin and manager view of every call synced from the company phones.
// The tab and all filters live in the address, so Back, refresh and shared links keep them.
// Contract: docs/CALL-MODULE-PLAN.md sections 5.3 and 9.3.
import { RefreshCw } from 'lucide-react';
import { useCallback, useMemo, useState } from 'react';
import { Page } from '../components/Layout.tsx';
import { Button, Card, Empty, PageHeader, cx } from '../components/ui.tsx';
import { useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { AccessTab } from './calls/Access.tsx';
import { CallsTab } from './calls/CallList.tsx';
import { LinkModal } from './calls/Dialogs.tsx';
import { OverviewTab } from './calls/Overview.tsx';
import { PhonesTab } from './calls/Phones.tsx';
import { StickyPlayer } from './calls/Player.tsx';
import { QueueTab } from './calls/Queue.tsx';
import { RecordingsTab } from './calls/Recordings.tsx';
import { PlayerCtx, useCallParams, type ChangedCall, type Lookups, type PlayItem, type TabKey } from './calls/shared.tsx';

export default function Calls() {
  const { can } = useAuth();
  const p = useCallParams();
  const monitor = can('calls.monitor');
  const manage = can('recording.manage');
  const access = can('user.manage');

  const tabs = useMemo(() => ([
    { key: 'overview', label: 'Overview', show: monitor },
    { key: 'calls', label: 'Calls', show: monitor },
    { key: 'recordings', label: 'Recordings', show: monitor },
    { key: 'queue', label: 'Review queue', show: manage },
    { key: 'phones', label: 'Phones', show: monitor || manage },
    { key: 'access', label: 'Access', show: access },
  ] as { key: TabKey; label: string; show: boolean }[]).filter((t) => t.show), [monitor, manage, access]);
  const tab = tabs.find((t) => t.key === p.get('tab'))?.key ?? tabs[0]?.key;

  // Choices for the filter pills. Employees are the people who hold, or held, a company phone.
  const { data: phones } = useApi<{ devices: { user_id: number; user_name: string }[] }>(monitor || manage ? '/call-devices' : null);
  const { data: staff } = useApi<{ teams: string[] }>(monitor ? '/call-monitor/employees' : null);
  const { data: projects } = useApi<{ projects: { id: number; name: string }[] }>(monitor ? '/projects' : null);
  const lookups: Lookups = useMemo(() => ({
    employees: [...new Map((phones?.devices ?? []).map((d) => [d.user_id, d.user_name])).entries()]
      .map(([id, name]) => ({ value: String(id), label: name })).sort((a, b) => a.label.localeCompare(b.label)),
    teams: (staff?.teams ?? []).map((t) => ({ value: t, label: t })),
    projects: (projects?.projects ?? []).map((x) => ({ value: String(x.id), label: x.name })),
  }), [phones, staff, projects]);

  // One player for the whole section. `stamp` goes up whenever something changed, and every open list loads again.
  const [current, setCurrent] = useState<PlayItem | null>(null);
  const [stamp, setStamp] = useState(0);
  const [linking, setLinking] = useState<PlayItem | null>(null);
  const changed = useCallback((call?: ChangedCall) => {
    setStamp((n) => n + 1);
    // A linked or unlinked call's recording moves to a new address, so the player must not keep the old one.
    if (call) setCurrent((now) => (now && (now.phone_call_id === call.phone_call_id || (now.parked && !!call.number && now.number === call.number)) ? null : now));
  }, []);
  const player = useMemo(() => ({ current, play: setCurrent, stamp, changed }), [current, stamp, changed]);

  if (!tab) {
    return (
      <Page>
        <PageHeader title="Calls and Recordings" />
        <Card><Empty title="You do not have access to this section">Ask an admin to switch it on for your role.</Empty></Card>
      </Page>
    );
  }

  return (
    <PlayerCtx.Provider value={player}>
      <Page>
        <PageHeader title="Calls and Recordings" subtitle="Calls, recordings and phone health from the company phones"
          actions={<Button onClick={() => changed()}><RefreshCw size={16} />Refresh</Button>} />
        <div className="scroll-thin mb-4 flex gap-1 overflow-x-auto border-b border-line" role="tablist" aria-label="Calls and Recordings">
          {tabs.map((t) => (
            <button key={t.key} type="button" role="tab" id={`calls-tab-${t.key}`} aria-selected={tab === t.key} aria-controls="calls-tabpanel" onClick={() => { if (tab !== t.key) p.go(t.key); }}
              className={cx('-mb-px border-b-2 px-3 py-2 text-sm whitespace-nowrap max-sm:py-2.5', tab === t.key ? 'border-brand font-medium text-brand-ink' : 'border-transparent text-muted hover:text-ink')}>{t.label}</button>
          ))}
        </div>
        <div role="tabpanel" id="calls-tabpanel" aria-labelledby={`calls-tab-${tab}`}>
          {tab === 'overview' && <OverviewTab p={p} lookups={lookups} />}
          {tab === 'calls' && <CallsTab p={p} lookups={lookups} />}
          {tab === 'recordings' && <RecordingsTab p={p} lookups={lookups} />}
          {tab === 'queue' && <QueueTab p={p} lookups={lookups} />}
          {tab === 'phones' && <PhonesTab p={p} />}
          {tab === 'access' && <AccessTab />}
        </div>
        {current && <StickyPlayer key={current.ref} item={current} onClose={() => setCurrent(null)} onLink={setLinking} />}
      </Page>
      {linking?.phone_call_id && (
        <LinkModal call={{ phone_call_id: linking.phone_call_id, number: linking.number, has_recording: true }} onClose={() => setLinking(null)}
          onDone={() => { setCurrent(null); setLinking(null); changed(); }} />
      )}
    </PlayerCtx.Provider>
  );
}
