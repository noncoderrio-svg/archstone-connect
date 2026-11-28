// Deleting in the call system, in plain steps: count what will go, say it in words, confirm (type DELETE
// for more than 20 items), delete, and offer Undo for 10 seconds. Everything goes to the Trash for 30 days.
// The same helper is used by the lists, the player, the Phones tab and the lead's call history.
import { RotateCcw, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { Badge, Button, Card, CardHeader, Empty, Modal, useConfirm, usePromptText, useToast, useAction } from '../../components/ui.tsx';
import { api, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { ago, dateTime, prettyDate } from '../../lib/format.ts';
import { ListLoading, LoadError, useReloadOnChange, usePlayer } from './shared.tsx';

export interface ItemRef { kind: 'recording' | 'parked' | 'call' | 'phone' | 'ai' | 'app'; id: number }
interface Preview { count: number; calls: number; recordings: number; ai: number; bytes: number; size_text: string; needs_typing: boolean }
interface Done extends Preview { items: ItemRef[]; storage?: { trash_bytes?: number } }

const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

/** "12 recordings, 340 MB" or "3 calls, with 2 recordings, 5.1 MB". */
export function wordsFor(p: Preview, target: 'recordings' | 'calls' | 'phone'): string {
  const parts: string[] = [];
  if (target === 'recordings') parts.push(plural(p.count, 'recording'));
  else if (target === 'calls') parts.push(plural(p.count, 'call'));
  else parts.push('this phone');
  if (target !== 'recordings' && p.recordings > 0) parts.push(`${target === 'phone' ? '' : 'with '}${plural(p.recordings, 'recording')}`.trim());
  if (target === 'phone' && p.calls > 0) parts.splice(1, 0, `${plural(p.calls, 'call')}`);
  if (p.ai > 0) parts.push(`${plural(p.ai, 'AI result')}`);
  if (p.bytes > 0) parts.push(p.size_text);
  return parts.join(', ');
}

/** The steps every delete shares. `onChanged` makes the lists on screen load again. */
export function useCallDelete(onChanged: () => void) {
  const confirm = useConfirm();
  const prompt = usePromptText();
  const toast = useToast();

  const undo = useCallback(async (items: ItemRef[]) => {
    try {
      await api.post('/call-trash/restore', { items });
      toast('Brought back.');
    } catch (e) {
      toast((e as Error).message, true);
    }
    onChanged();
  }, [toast, onChanged]);

  /** Counts, confirms, deletes, offers Undo. Returns true when something was deleted. */
  const run = useCallback(async (o: { path: string; body: Record<string, unknown>; target: 'recordings' | 'calls' | 'phone'; title: string; intro?: ReactNode; extra?: ReactNode; done?: (d: Done) => void }) => {
    let preview: Preview & { dry_run: true };
    try {
      preview = await api.post(o.path, { ...o.body, dry_run: true });
    } catch (e) {
      toast((e as Error).message, true);
      return false;
    }
    if (o.target !== 'phone' && preview.count === 0) { toast('There is nothing to delete here.', true); return false; }
    const said = wordsFor(preview, o.target);
    const yes = await confirm({
      title: o.title,
      confirmLabel: 'Delete',
      danger: true,
      body: (
        <div className="space-y-2">
          {o.intro}
          <p>This will delete <span className="font-semibold text-ink">{said}</span>.</p>
          <p>They go to the Trash and stay there for 30 days. You can bring them back from the Trash tab, or with Undo straight after. After 30 days they are removed for good.</p>
          <p className="text-muted">Nothing on the employee&apos;s phone is touched, and no lead is deleted.</p>
          {o.extra}
        </div>
      ),
    });
    if (!yes) return false;
    let typed: string | undefined;
    if (preview.needs_typing) {
      const text = await prompt({ title: `Delete ${said}?`, label: 'This is a big delete. Type the word DELETE to go on.', confirmLabel: 'Delete', required: true });
      if (text !== 'DELETE') { toast(text === null ? 'Nothing was deleted.' : 'That was not the word DELETE. Nothing was deleted.', true); return false; }
      typed = text;
    }
    try {
      const out = await api.post<Done>(o.path, { ...o.body, confirm: typed });
      const items = out.items;
      toast(`Deleted ${said}.${out.bytes ? ` Freed ${out.size_text}.` : ''}`, { action: { label: 'Undo', onClick: () => void undo(items) }, duration: 10000 });
      o.done?.(out);
      onChanged();
      return true;
    } catch (e) {
      toast((e as Error).message, true);
      return false;
    }
  }, [confirm, prompt, toast, undo, onChanged]);

  return {
    /** One or more recordings by ref ("r12" on a lead, "p5" waiting for a lead). */
    recordings: (refs: string[], label = '') => run({
      path: '/call-delete/recordings', body: { refs }, target: 'recordings', title: refs.length === 1 ? `Delete this recording${label ? ` of ${label}` : ''}?` : `Delete ${refs.length} recordings?`,
      intro: <p className="text-muted">The calls stay in the call list. They will say the recording was deleted.</p>,
    }),
    /** Everything the list is showing, by the same filters. */
    recordingsByFilter: (filter: Record<string, string>) => run({
      path: '/call-delete/recordings', body: { filter }, target: 'recordings', title: 'Delete all these recordings?',
      intro: <p className="text-muted">Every recording that matches your filters, on every page.</p>,
    }),
    calls: (ids: number[], label = '') => run({
      path: '/call-delete/calls', body: { ids }, target: 'calls', title: ids.length === 1 ? `Delete this call${label ? ` with ${label}` : ''}?` : `Delete ${ids.length} calls?`,
      intro: <p className="text-muted">The call disappears from every list, count and report, with its recordings and AI results.</p>,
    }),
    callsByFilter: (filter: Record<string, string>) => run({
      path: '/call-delete/calls', body: { filter }, target: 'calls', title: 'Delete all these calls?',
      intro: <p className="text-muted">Every call that matches your filters, on every page, with its recordings and AI results.</p>,
    }),
    /** The review queue's "older than 30 days". */
    oldQueueCalls: (kind: string) => run({
      path: '/call-delete/calls', body: { queue: { older_than_days: 30, kind } }, target: 'calls', title: 'Delete review calls older than 30 days?',
      intro: <p className="text-muted">Only calls still waiting for review that are more than 30 days old. Newer calls stay.</p>,
    }),
    /** Only the AI summary, transcript and suggestions of one recording. */
    ai: async (recordingId: number) => {
      const yes = await confirm({
        title: 'Delete the AI summary and transcript?', confirmLabel: 'Delete', danger: true,
        body: <p>The AI summary, the transcript and any suggested follow-ups of this call go to the Trash for 30 days. The recording itself stays.</p>,
      });
      if (!yes) return false;
      try {
        const out = await api.post<{ items: ItemRef[] }>(`/call-delete/ai/${recordingId}`);
        toast('AI results deleted.', { action: { label: 'Undo', onClick: () => void undo(out.items) }, duration: 10000 });
        onChanged();
        return true;
      } catch (e) {
        toast((e as Error).message, true);
        return false;
      }
    },
    /** The uploaded phone app file. */
    app: async (versionName: string) => {
      const yes = await confirm({
        title: 'Delete the phone app file?', confirmLabel: 'Delete', danger: true,
        body: <p>Version {versionName} of the Call Sync app can no longer be downloaded until you upload a new file. It stays in the Trash for 30 days. Phones that already have the app are not affected.</p>,
      });
      if (!yes) return false;
      try {
        const out = await api.post<{ items: ItemRef[] }>('/call-delete/app');
        toast('App file deleted.', { action: { label: 'Undo', onClick: () => void undo(out.items) }, duration: 10000 });
        onChanged();
        return true;
      } catch (e) {
        toast((e as Error).message, true);
        return false;
      }
    },
    /** Opens the Phones delete dialog's own confirmation, then offers Undo the same way. */
    phone: run,
    undo,
  };
}

/** The Delete item of a row's menu: red, one step away, never a big easy button. Returns nothing without permission. */
export const useCanDelete = () => useAuth().can('calls.delete');

// ---------- Delete a phone ----------
export function DeletePhoneModal({ device, onClose, onDone }: { device: { id: number; name: string; model: string; user_name: string }; onClose: () => void; onDone: () => void }) {
  const del = useCallDelete(onDone);
  const [withCalls, setWithCalls] = useState(false);
  const [busy, setBusy] = useState(false);
  const name = device.name || device.model || 'this phone';
  const go = async () => {
    setBusy(true);
    const ok = await del.phone({
      path: `/call-delete/phones/${device.id}`, body: { with_calls: withCalls }, target: 'phone', title: `Delete ${name}?`,
      intro: <p>{device.user_name}&apos;s phone is signed out for good and taken off the list. {withCalls ? '' : 'Its calls and recordings stay in the CRM.'}</p>,
    });
    setBusy(false);
    if (ok) onClose();
  };
  return (
    <Modal title={`Delete ${name}?`} onClose={onClose}
      footer={<><Button onClick={onClose}>Cancel</Button><Button variant="danger" busy={busy} onClick={() => void go()}><Trash2 size={15} />Continue</Button></>}>
      <div className="space-y-3 text-sm text-body">
        <p>{name} ({device.user_name}) is signed out and removed from the list. Its sign-in stops working at once. Nothing on the phone itself is touched.</p>
        <label className="flex items-start gap-2 text-ink">
          <input type="checkbox" className="mt-0.5 size-4" checked={withCalls} onChange={(e) => setWithCalls(e.target.checked)} />
          <span>Also delete this phone&apos;s calls and recordings</span>
        </label>
        <p className="text-muted">{withCalls ? 'You will see how many calls and recordings that is before anything is deleted.' : 'Without this, the calls and recordings of this phone stay where they are.'}</p>
      </div>
    </Modal>
  );
}

// ---------- The Trash tab ----------
interface TrashItem {
  kind: ItemRef['kind']; id: number; ref: string; title: string; detail: string; bytes: number; also: string;
  deleted_at: string; deleted_by_name: string; days_left: number; purge_on: string;
}
const KIND_WORDS: Record<ItemRef['kind'], string> = { recording: 'Recording', parked: 'Recording', call: 'Call', phone: 'Phone', ai: 'AI results', app: 'App file' };

export function TrashTab() {
  const { data, error, loading, reload } = useApi<{ items: TrashItem[]; total: number; size_text: string; keep_days: number }>('/call-trash');
  useReloadOnChange(reload);
  const { changed } = usePlayer();
  const toast = useToast();
  const confirm = useConfirm();
  const prompt = usePromptText();
  const { busy, run } = useAction();
  const [typing, setTyping] = useState(false);
  const refresh = () => { void reload(); changed(); };

  const restore = async (items: ItemRef[]) => {
    const ok = await run(() => api.post('/call-trash/restore', { items }), 'Brought back.');
    if (ok) refresh();
  };
  const removeForGood = async (items: ItemRef[] | undefined, said: string) => {
    const yes = await confirm({
      title: items ? 'Remove for good?' : 'Empty the Trash?', confirmLabel: 'Remove for good', danger: true,
      body: <p>{said} will be removed for good, with their recording files. This cannot be undone and there is no Undo.</p>,
    });
    if (!yes) return;
    const text = await prompt({ title: 'Remove for good', label: 'Type the word DELETE to go on.', confirmLabel: 'Remove for good', required: true });
    if (text !== 'DELETE') { toast('Nothing was removed.', true); return; }
    setTyping(true);
    try {
      const out = await api.post<{ size_text: string; bytes: number }>('/call-trash/purge', { items, confirm: 'DELETE' });
      toast(`Removed for good.${out.bytes ? ` ${out.size_text} freed.` : ''}`);
      refresh();
    } catch (e) {
      toast((e as Error).message, true);
    } finally {
      setTyping(false);
    }
  };

  useEffect(() => { void reload(); }, [reload]);
  if (loading && !data) return <Card><ListLoading /></Card>;
  if (error || !data) return <Card><LoadError error={error} onRetry={() => void reload()} /></Card>;
  return (
    <Card>
      <CardHeader title="Trash" hint={`Deleted items stay here for ${data.keep_days} days, then they are removed for good`}
        action={data.total > 0 ? <Button size="sm" variant="danger" busy={typing} onClick={() => void removeForGood(undefined, `Everything in the Trash (${plural(data.total, 'item')}, ${data.size_text})`)}><Trash2 size={14} />Empty trash</Button> : undefined} />
      {!data.items.length ? <Empty title="The Trash is empty">Calls, recordings, phones and AI results you delete wait here for 30 days, so a mistake can be undone.</Empty> : (
        <ul className="divide-y divide-line">
          {data.items.map((i) => (
            <li key={i.ref} className="flex flex-wrap items-center gap-x-3 gap-y-2 px-4 py-2.5 text-sm">
              <div className="min-w-0 flex-1 basis-64">
                <p className="flex flex-wrap items-center gap-2 font-medium text-ink"><Badge>{KIND_WORDS[i.kind]}</Badge><span className="truncate">{i.title}</span></p>
                <p className="truncate text-[13px] text-muted">{[i.detail, i.also, i.bytes ? `${(i.bytes / 1048576).toFixed(1)} MB` : ''].filter(Boolean).join(' · ')}</p>
                <p className="text-[13px] text-muted">Deleted {ago(i.deleted_at)}{i.deleted_by_name ? ` by ${i.deleted_by_name}` : ''} · {i.days_left === 0 ? 'removed for good today' : `removed for good on ${prettyDate(i.purge_on)}, ${plural(i.days_left, 'day')} left`}</p>
              </div>
              <div className="flex items-center gap-1.5">
                <Button size="sm" disabled={busy} onClick={() => void restore([{ kind: i.kind, id: i.id }])}><RotateCcw size={14} />Restore</Button>
                <Button size="sm" variant="ghost" className="text-red-700 dark:text-red-400" onClick={() => void removeForGood([{ kind: i.kind, id: i.id }], i.title)}>Remove for good</Button>
              </div>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}

/** A tick box for one row. */
export function RowCheck({ checked, onChange, label }: { checked: boolean; onChange: (next: boolean) => void; label: string }) {
  return <input type="checkbox" aria-label={label} checked={checked} onChange={(e) => onChange(e.target.checked)} className="size-4 shrink-0 cursor-pointer accent-[var(--color-brand,#1d4ed8)]" />;
}

/** Keeps a set of picked keys, and forgets them when the list underneath changes. */
export function usePicked(resetOn: unknown) {
  const [picked, setPicked] = useState<Set<string>>(new Set());
  useEffect(() => { setPicked(new Set()); }, [resetOn]);
  const toggle = (key: string, on: boolean) => setPicked((s) => { const n = new Set(s); if (on) n.add(key); else n.delete(key); return n; });
  const setAll = (keys: string[], on: boolean) => setPicked(on ? new Set(keys) : new Set());
  return { picked, toggle, setAll, clear: () => setPicked(new Set()) };
}

/** The filters in force, ready to send for "delete everything matching". Page numbers are left out. */
export function filterOf(query: string): Record<string, string> {
  const out: Record<string, string> = {};
  new URLSearchParams(query).forEach((v, k) => { if (k !== 'page' && k !== 'page_size') out[k] = v; });
  return out;
}

