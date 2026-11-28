// Dialogs for deciding what a call is: link it to a lead, create a lead from it, or set it aside.
// A lead is never created automatically: a person fills in the normal lead form and saves it.
import { Check, Search } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import { SOURCES } from '../../../../shared/domain.ts';
import { Badge, Button, ErrorNote, Input, Modal, SelectField, TextField, TextareaField, cx, useAction, useToast } from '../../components/ui.tsx';
import { api, useApi } from '../../lib/api.ts';
import { prettyPhone } from '../../lib/format.ts';
import { numberText, type Candidate } from './shared.tsx';

/** The call being decided on. Only the id is trusted by the server; the rest is for showing. */
export interface CallTarget {
  phone_call_id: number;
  number: string;
  number_masked?: boolean;
  candidates?: Candidate[];
  same_number_calls?: number;
  current_lead?: { id: number; name: string } | null;
  has_recording?: boolean;
}

interface LeadHit { id: number; name: string; phone: string; stage: string; project_name?: string | null; owner_name?: string | null }

function LeadChoice({ lead, selected, onPick, note }: { lead: LeadHit; selected: boolean; onPick: () => void; note?: string }) {
  return (
    <button type="button" role="option" aria-selected={selected} onClick={onPick}
      className={cx('flex w-full items-center gap-2 rounded-lg border px-3 py-2 text-left text-sm', selected ? 'border-brand bg-brand-soft' : 'border-line hover:bg-surface-2')}>
      <span className="min-w-0 flex-1">
        <span className="block truncate font-medium text-ink">{lead.name}</span>
        <span className="block truncate text-[13px] text-muted">
          {[prettyPhone(lead.phone), lead.stage, lead.project_name, lead.owner_name && `with ${lead.owner_name}`, note].filter(Boolean).join(' · ')}
        </span>
      </span>
      {selected && <Check size={16} className="shrink-0 text-brand-ink" />}
    </button>
  );
}

export function LinkModal({ call, onClose, onDone }: { call: CallTarget; onClose: () => void; onDone: () => void }) {
  const toast = useToast();
  const { busy, run } = useAction();
  const candidates = call.candidates ?? [];
  const [picked, setPicked] = useState<LeadHit | null>(candidates.length === 1 ? candidates[0] : null);
  const [text, setText] = useState('');
  const [query, setQuery] = useState('');
  const [remember, setRemember] = useState(false);
  useEffect(() => {
    const t = setTimeout(() => setQuery(text.trim()), 300);
    return () => clearTimeout(t);
  }, [text]);
  const { data, error, loading } = useApi<{ leads: LeadHit[] }>(query.length >= 2 ? `/leads?${new URLSearchParams({ q: query, page: '1' })}` : null);
  const hits = (data?.leads ?? []).slice(0, 8);
  const others = call.same_number_calls ?? 0;

  const submit = async () => {
    if (!picked) return;
    const r = await run(() => api.post<{ moved_recordings: number; also_linked: number }>(`/phone-calls/${call.phone_call_id}/link`, { lead_id: picked.id, remember }));
    if (!r) return;
    const extra = [
      r.moved_recordings ? `${r.moved_recordings} ${r.moved_recordings === 1 ? 'recording' : 'recordings'} filed on the lead` : '',
      r.also_linked ? `${r.also_linked} more ${r.also_linked === 1 ? 'call' : 'calls'} from this number linked too` : '',
    ].filter(Boolean).join(', ');
    toast(`Call linked to ${picked.name}.${extra ? ` ${extra}.` : ''}`);
    onDone();
  };

  return (
    <Modal title={call.current_lead ? 'Move this call to another lead' : 'Link this call to a lead'} onClose={onClose} wide>
      <div className="space-y-3">
        <p className="text-sm text-body">
          Call with <span className="font-medium text-ink">{numberText(call.number)}</span>{call.current_lead && <>, now on <span className="font-medium text-ink">{call.current_lead.name}</span></>}.
          {' '}The call and its recording will show on the lead you choose.
        </p>
        {!!candidates.length && (
          <div>
            <p className="mb-1 text-[13px] font-medium text-body">Leads that already have this number</p>
            <div role="listbox" aria-label="Leads with this number" className="space-y-1.5">
              {candidates.map((c) => <LeadChoice key={c.id} lead={c} selected={picked?.id === c.id} onPick={() => setPicked(c)} />)}
            </div>
          </div>
        )}
        <div>
          <label htmlFor="link-lead-search" className="mb-1 block text-[13px] font-medium text-body">{candidates.length ? 'Or find another lead' : 'Find the lead'}</label>
          <div className="relative">
            <Search size={15} className="absolute top-3 left-3 text-muted" />
            <Input id="link-lead-search" className="pl-9" placeholder="Type a name or phone number" value={text} onChange={(e) => setText(e.target.value)} autoComplete="off" />
          </div>
          {query.length >= 2 && (
            <div role="listbox" aria-label="Leads found" className="mt-2 space-y-1.5">
              {loading && <p className="text-[13px] text-muted">Searching…</p>}
              {error && <ErrorNote>{error}</ErrorNote>}
              {!loading && !error && !hits.length && <p className="text-[13px] text-muted">No lead found for "{query}". Check the spelling, or create a new lead from this call.</p>}
              {hits.map((l) => <LeadChoice key={l.id} lead={l} selected={picked?.id === l.id} onPick={() => setPicked(l)} />)}
            </div>
          )}
        </div>
        {picked && <p className="text-sm text-body">Chosen lead: <Badge tone="brand">{picked.name}</Badge></p>}
        {!!call.number && (
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={remember} onChange={(e) => setRemember(e.target.checked)} />
            <span>
              Save this number on the lead as another number, so later calls from it link by themselves.
              {others > 0 && ` ${others} more waiting ${others === 1 ? 'call' : 'calls'} from this number will be linked too.`}
            </span>
          </label>
        )}
        <div className="flex justify-end gap-2 pt-1">
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" busy={busy} disabled={!picked} onClick={() => void submit()}>Link call</Button>
        </div>
      </div>
    </Modal>
  );
}

/** The normal lead form with the caller's number filled in. Saving it creates the lead the usual way, then links the call. */
export function CreateLeadModal({ call, onClose, onDone }: { call: CallTarget; onClose: () => void; onDone: () => void }) {
  const toast = useToast();
  const { data: p } = useApi('/projects');
  const { busy, run } = useAction();
  const [f, setF] = useState({ name: '', phone: call.number_masked ? '' : call.number, source: 'Manual', project_id: '', configuration: '', budget_lakhs: '', notes: '' });
  const set = (k: string, v: string) => setF((s) => ({ ...s, [k]: v }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const lead = await run(() => api.post<{ id: number; created: boolean }>('/leads', {
      name: f.name, phone: f.phone, email: '', source: f.source,
      project_id: f.project_id ? Number(f.project_id) : null,
      configuration: f.configuration, budget_lakhs: f.budget_lakhs ? Number(f.budget_lakhs) : null,
      timeline: '', notes: f.notes, wa_opt_in: false,
    }));
    if (!lead) return;
    try {
      await api.post(`/phone-calls/${call.phone_call_id}/link`, { lead_id: lead.id, remember: false });
      toast(lead.created ? 'Lead created and the call linked to it.' : 'A lead with this number already existed. The call was linked to it.');
    } catch (err) {
      // The lead is saved. Calls from its number are also matched by the server within about ten minutes.
      toast(`The lead was saved, but the call could not be linked: ${(err as Error).message}`, true);
    }
    onDone();
  };

  return (
    <Modal title="Create a lead from this call" onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <p className="text-[13px] text-muted">This is the normal Add lead form. The lead is created only when you save it.</p>
        <TextField label="Full name" required value={f.name} onChange={(e) => set('name', e.target.value)} />
        <TextField label="Phone" type="tel" required placeholder="98XXXXXXXX" value={f.phone} onChange={(e) => set('phone', e.target.value)}
          hint={call.number_masked ? 'Phone numbers are hidden for your role, so type the number if you know it.' : undefined} />
        <div className="grid grid-cols-2 gap-3">
          <SelectField label="Source" value={f.source} onChange={(e) => set('source', e.target.value)}>
            {SOURCES.map((s) => <option key={s}>{s}</option>)}
          </SelectField>
          <SelectField label="Project" value={f.project_id} onChange={(e) => set('project_id', e.target.value)}>
            <option value="">Not decided</option>
            {p?.projects?.map((x: { id: number; name: string }) => <option key={x.id} value={x.id}>{x.name}</option>)}
          </SelectField>
          <TextField label="Configuration" placeholder="e.g. 2 BHK" value={f.configuration} onChange={(e) => set('configuration', e.target.value)} />
          <TextField label="Budget (₹ Lakhs)" type="number" min="1" value={f.budget_lakhs} onChange={(e) => set('budget_lakhs', e.target.value)} />
        </div>
        <TextareaField label="Notes" value={f.notes} onChange={(e) => set('notes', e.target.value)} />
        <div className="flex justify-end gap-2 pt-1">
          <Button onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="primary" busy={busy}>Create lead and link call</Button>
        </div>
      </form>
    </Modal>
  );
}

const REASONS: [string, string][] = [['personal', 'Personal call'], ['vendor', 'Vendor or supplier'], ['wrong_number', 'Wrong number'], ['other', 'Other']];

export function DismissModal({ call, onClose, onDone }: { call: CallTarget; onClose: () => void; onDone: () => void }) {
  const toast = useToast();
  const { busy, run } = useAction();
  const [reason, setReason] = useState('personal');
  const [ignore, setIgnore] = useState(false);
  const [remove, setRemove] = useState(false);
  const submit = async () => {
    const r = await run(() => api.post<{ ignored: boolean; deleted_recordings: number }>(`/phone-calls/${call.phone_call_id}/dismiss`, { reason, ignore_number: ignore, delete_recording: remove }));
    if (!r) return;
    toast(['Call set aside.', r.ignored ? 'The number is now ignored.' : '', r.deleted_recordings ? 'Its recording was deleted.' : ''].filter(Boolean).join(' '));
    onDone();
  };
  return (
    <Modal title="Not a customer call" onClose={onClose}>
      <div className="space-y-3">
        <p className="text-sm text-body">The call with <span className="font-medium text-ink">{numberText(call.number)}</span> leaves the review list. It is kept, not deleted, and can be brought back from the Calls tab.</p>
        <SelectField label="Why?" value={reason} onChange={(e) => setReason(e.target.value)}>
          {REASONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </SelectField>
        {!!call.number && (
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={ignore} onChange={(e) => setIgnore(e.target.checked)} />
            <span>Ignore this number from now on. Its calls stay out of the review list and its recordings are not uploaded.</span>
          </label>
        )}
        {call.has_recording && (
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={remove} onChange={(e) => setRemove(e.target.checked)} />
            <span>Delete the recording of this call from the CRM. This cannot be undone. The copy on the phone is not touched.</span>
          </label>
        )}
        <div className="flex justify-end gap-2 pt-1">
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" busy={busy} onClick={() => void submit()}>Set aside</Button>
        </div>
      </div>
    </Modal>
  );
}
