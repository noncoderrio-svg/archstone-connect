import {
  AlarmClock, ArrowRightLeft, CalendarCheck, CalendarPlus, Check, ChevronLeft, ClipboardList, Contact, Ellipsis, FileText, FolderOpen, HardDriveUpload, Handshake,
  History, IndianRupee, Mail, MapPin, MessageCircle, MessageSquareText, Pencil, Phone, PhoneCall, ShieldAlert, ShieldCheck, Sparkles, TriangleAlert, Upload, Users,
} from 'lucide-react';
import { Suspense, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { BOARD_STAGES, BUYER_FIELDS, DISPOSITIONS, DOCUMENT_TYPES, LANGUAGES, LOST_REASONS, STAGES, isManager, isViewOnly, CLOSING_ROLES } from '../../../shared/domain.ts';
import { ActivityTimeline, nextOpenStep } from '../components/ActivityTimeline.tsx';
import { CallHistory } from '../components/CallHistory.tsx';
import { ConfirmErase, EraseButton } from '../components/Erase.tsx';
import { openAssistant } from '../components/Assistant.tsx';
import { RichText } from '../components/RichText.tsx';
import { ScoreCard } from '../components/ScoreCard.tsx';
import { LabelButton, LabelChip, useLabels } from '../components/Labels.tsx';
import { DuplicateModal, FlagChips, LiveBanner, TeamModal, teamTag, useCallCheck, usePresence } from '../components/LeadFlags.tsx';
import { Page } from '../components/Layout.tsx';
import { changedOnly } from '../components/shared/noted.ts';
import { whoBody, type PeoplePage, type Who } from '../components/shared/types.ts';
import { useWhose } from '../components/shared/useWhose.tsx';
import {
  Badge, Input, Button, Card, CardHeader, CountUp, Empty, ErrorNote, IconChip, LinkButton, Menu, Modal, Notice, Ring, Select, SelectField, Spinner, TempBadge, TextField, Textarea,
  Skeleton, Tabs, TextareaField, cx, useAction, useCardLink, useConfirm, useToast,
} from '../components/ui.tsx';
import { downloadFile, useFileViewer } from '../components/FileViewer.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { ago, dateTime, downloadVcard, googleCalendarLink, isOverdue, lakhs, localToUtc, prettyPhone } from '../lib/format.ts';
import { callSeconds, emailLink, placeCall, smsLink } from '../lib/calling.ts';
import { lazyPage } from '../lib/lazy.ts';
import { postOrQueue } from '../lib/offline.ts';

// Admins and managers only, so these load on their own.
const PeopleView = lazyPage(() => import('../components/shared/PeopleView.tsx'));
const ShareDialog = lazyPage(() => import('../components/shared/ShareDialog.tsx'));

/** "Set follow-up", or "Set follow-up for Asha" when it goes on one person's part. */
const titleFor = (title: string, who: Who) => (who.part ? `${title} for ${who.part.name}` : title);

function CallModal({ id, onClose }: { id: number; onClose: () => void }) {
  const [disposition, setDisposition] = useState<string>('Connected');
  const [notes, setNotes] = useState('');
  const { busy, run } = useAction();
  const toast = useToast();
  const submit = async () => {
    const result = await run(() => postOrQueue(`/leads/${id}/call`, { disposition, notes, duration_seconds: callSeconds() }));
    if (result) {
      toast(result === 'sent' ? 'Call logged' : 'Saved. It will send when you are back online.');
      onClose();
    }
  };
  return (
    <Modal title="Log call" onClose={onClose}>
      <div className="grid grid-cols-2 gap-2">
        {DISPOSITIONS.map((d) => (
          <Button key={d} variant={d === disposition ? 'primary' : 'secondary'} onClick={() => setDisposition(d)}>{d}</Button>
        ))}
      </div>
      <div className="mt-3"><TextareaField label="Notes" value={notes} onChange={(e) => setNotes(e.target.value)} /></div>
      <div className="mt-3 flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} onClick={submit}>Save</Button></div>
    </Modal>
  );
}

function TaskModal({ id, who, onClose }: { id: number; who: Who; onClose: () => void }) {
  const [f, setF] = useState({ type: 'Call back', due: '', notes: '' });
  const { busy, run } = useAction();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (await run(() => api.post(`/leads/${id}/tasks`, { type: f.type, due_at: localToUtc(f.due), notes: f.notes, ...whoBody(who) }), 'Follow-up set')) onClose();
  };
  return (
    <Modal title={titleFor('Set follow-up', who)} onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <SelectField label="Type" value={f.type} onChange={(e) => setF({ ...f, type: e.target.value })}>
          {['Call back', 'Send WhatsApp', 'Send cost sheet', 'Meeting', 'Email'].map((t) => <option key={t}>{t}</option>)}
        </SelectField>
        <TextField label="Due" type="datetime-local" required value={f.due} onChange={(e) => setF({ ...f, due: e.target.value })} />
        <TextareaField label="Notes" value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} />
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>Save</Button></div>
      </form>
    </Modal>
  );
}

function VisitModal({ lead, who, onClose }: { lead: any; who: Who; onClose: () => void }) {
  const { data } = useApi('/projects');
  const [f, setF] = useState({ project_id: lead.project_id ?? '', when: '', pickup: false });
  const { busy, run } = useAction();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const r = await run(() => api.post('/visits', { lead_id: lead.id, project_id: Number(f.project_id), scheduled_at: localToUtc(f.when), pickup: f.pickup, ...whoBody(who) }));
    if (r) onClose();
  };
  return (
    <Modal title={titleFor('Schedule site visit', who)} onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <SelectField label="Project" required value={f.project_id} onChange={(e) => setF({ ...f, project_id: e.target.value })}>
          <option value="">Choose a project</option>
          {data?.projects.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
        </SelectField>
        <TextField label="Date and time" type="datetime-local" required value={f.when} onChange={(e) => setF({ ...f, when: e.target.value })} />
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="accent-[var(--brand)]" checked={f.pickup} onChange={(e) => setF({ ...f, pickup: e.target.checked })} />Customer needs pickup</label>
        <p className="text-[13px] text-muted">A check-in code is sent on WhatsApp when the customer has allowed messages.</p>
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>Schedule</Button></div>
      </form>
    </Modal>
  );
}

function HandoffModal({ id, who, onClose }: { id: number; who: Who; onClose: () => void }) {
  const { data } = useApi('/directory');
  const [f, setF] = useState({ sales_id: '', notes: '' });
  const { busy, run } = useAction();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (await run(() => api.post(`/leads/${id}/handoff`, { sales_id: Number(f.sales_id), notes: f.notes, ...whoBody(who) }), 'Lead handed to closing manager')) onClose();
  };
  return (
    <Modal title={who.part ? `Hand off ${who.part.name}'s part` : 'Hand off to a closing manager'} onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <SelectField label="Closing manager" required value={f.sales_id} onChange={(e) => setF({ ...f, sales_id: e.target.value })}>
          <option value="">Choose</option>
          {data?.users.filter((u: any) => (CLOSING_ROLES as readonly string[]).includes(u.role)).map((u: any) => <option key={u.id} value={u.id}>{u.name}</option>)}
        </SelectField>
        <TextareaField label="Handoff notes" required hint="What the customer wants, and the best time to call." value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} />
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>Hand off</Button></div>
      </form>
    </Modal>
  );
}

function BookingModal({ lead, who, onClose }: { lead: any; who: Who; onClose: () => void }) {
  const { data } = useApi(lead.project_id ? `/projects/${lead.project_id}/units` : null, ['inventory']);
  const [f, setF] = useState({ unit_id: '', amount: '', discount: '0', note: '' });
  const { busy, run } = useAction();
  const toast = useToast();
  const { user, on } = useAuth();
  const units = data?.units.filter((u: any) => !u.pending_booking && (u.status === 'Available' || (u.status === 'Hold' && u.lead_id === lead.id))) ?? [];
  const pick = (unitId: string) => {
    const u = units.find((x: any) => String(x.id) === unitId);
    setF({ ...f, unit_id: unitId, amount: u?.price_lakhs ? String(u.price_lakhs) : '' });
  };
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const body = { lead_id: lead.id, amount_lakhs: Number(f.amount), discount_percent: Number(f.discount), note: f.note, ...whoBody(who) };
    const r = await run(() => api.post(`/units/${f.unit_id}/book`, body));
    if (r) { toast(r.status === 'booked' ? 'Flat booked' : 'Booking sent for approval'); onClose(); }
  };
  return (
    <Modal title={titleFor(user!.role === 'admin' ? 'Book a flat' : 'Request booking', who)} onClose={onClose}>
      {!lead.project_id ? <Notice>Choose a project for this lead first.</Notice> : (
        <form onSubmit={submit} className="space-y-3">
          <SelectField label="Unit" required value={f.unit_id} onChange={(e) => pick(e.target.value)}>
            <option value="">{units.length ? 'Choose an available unit' : 'No units available'}</option>
            {units.map((u: any) => <option key={u.id} value={u.id}>Tower {u.tower} · {u.number} · {u.configuration} · {lakhs(u.price_lakhs)}</option>)}
          </SelectField>
          <div className={on('discounts') ? 'grid grid-cols-2 gap-3' : ''}>
            <TextField label="Amount (₹ Lakhs)" type="number" step="0.01" min="1" required value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} />
            {/* Discount approvals switched off: no discount can be asked for. */}
            {on('discounts') && <TextField label="Discount (%)" type="number" step="0.1" min="0" max="50" value={f.discount} onChange={(e) => setF({ ...f, discount: e.target.value })} />}
          </div>
          <TextareaField label="Note for approver" value={f.note} onChange={(e) => setF({ ...f, note: e.target.value })} />
          <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>{user!.role === 'admin' ? 'Book now' : 'Send for approval'}</Button></div>
        </form>
      )}
    </Modal>
  );
}

/** `everyone`: an admin correcting the customer's details on a shared lead. Notes, labels and buyer details belong to each person, so they are not here. */
function EditModal({ lead, everyone, onClose }: { lead: any; everyone?: boolean; onClose: () => void }) {
  const { data } = useApi('/projects');
  const [f, setF] = useState({
    name: lead.name, email: lead.email, project_id: lead.project_id ?? '', configuration: lead.configuration, budget_lakhs: lead.budget_lakhs ?? '',
    preferred_location: lead.preferred_location, timeline: lead.timeline, notes: lead.notes, labels: (lead.labels as string[]).join(', '),
  });
  // As it was when the form opened: the page behind it can load newer values meanwhile.
  const [opened] = useState(f);
  const [profile, setProfile] = useState<Record<string, string>>(JSON.parse(lead.profile || '{}'));
  const { busy, run } = useAction();
  const set = (k: string, v: string) => setF((s) => ({ ...s, [k]: v }));
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const facts = ({ notes: _n, labels: _l, ...x }: typeof f) => ({ ...x, project_id: x.project_id ? Number(x.project_id) : null, budget_lakhs: x.budget_lakhs === '' ? null : Number(x.budget_lakhs) });
    // On a shared lead only what was changed is sent, so what each person noted themselves stays.
    const body = everyone ? changedOnly(facts(f), facts(opened)) : { ...facts(f), notes: f.notes, profile, labels: f.labels.split(',').map((l: string) => l.trim()).filter(Boolean) };
    if (!Object.keys(body).length) return onClose();
    if (await run(() => api.patch(`/leads/${lead.id}`, body), 'Lead updated')) onClose();
  };
  return (
    <Modal title="Edit requirement" onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        {everyone && <p className="text-[13px] text-muted">These are the customer's own details. A change here reaches everyone on this lead. The project is the one the customer asked about: each person's own project is changed in People.</p>}
        <TextField label="Full name" required value={f.name} onChange={(e) => set('name', e.target.value)} />
        <TextField label="Email" type="email" value={f.email} onChange={(e) => set('email', e.target.value)} />
        <div className="grid grid-cols-2 gap-3">
          <SelectField label="Project" value={f.project_id} onChange={(e) => set('project_id', e.target.value)}>
            <option value="">Not decided</option>{data?.projects.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
          </SelectField>
          <TextField label="Configuration" value={f.configuration} onChange={(e) => set('configuration', e.target.value)} />
          <TextField label="Budget (₹ Lakhs)" type="number" value={f.budget_lakhs} onChange={(e) => set('budget_lakhs', e.target.value)} />
          <TextField label="Preferred location" value={f.preferred_location} onChange={(e) => set('preferred_location', e.target.value)} />
        </div>
        <SelectField label="Buying timeline" value={f.timeline} onChange={(e) => set('timeline', e.target.value)}>
          <option value="">Unknown</option>{['Immediately', 'Within 3 months', 'Within 6 months', 'Exploring'].map((t) => <option key={t}>{t}</option>)}
        </SelectField>
        {!everyone && <details className="rounded-lg border border-line px-3 py-2">
          <summary className="min-h-8 cursor-pointer py-1 text-sm font-medium text-ink">Buyer details</summary>
          <div className="mt-2 grid grid-cols-2 gap-3 pb-1">
            {BUYER_FIELDS.map((b) => ('options' in b ? (
              <SelectField key={b.key} label={b.label} value={profile[b.key] ?? ''} onChange={(e) => setProfile({ ...profile, [b.key]: e.target.value })}>
                <option value="">Not known</option>{b.options.map((o) => <option key={o}>{o}</option>)}
              </SelectField>
            ) : (
              <TextField key={b.key} label={b.label} type={'type' in b ? b.type : 'text'} value={profile[b.key] ?? ''} onChange={(e) => setProfile({ ...profile, [b.key]: e.target.value })} />
            )))}
          </div>
        </details>}
        {!everyone && <TextField label="Labels" hint="Separate with commas." value={f.labels} onChange={(e) => set('labels', e.target.value)} />}
        {!everyone && <TextareaField label="Notes" value={f.notes} onChange={(e) => set('notes', e.target.value)} />}
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>Save</Button></div>
      </form>
    </Modal>
  );
}

function ScriptModal({ project, onClose }: { project: any; onClose: () => void }) {
  return (
    <Modal title={`Call script: ${project.name}`} onClose={onClose} wide>
      <h3 className="text-[13px] font-semibold">Script</h3>
      <p className="mb-3 text-sm whitespace-pre-line">{project.call_script || 'No script added yet. Add one in Projects.'}</p>
      <h3 className="text-[13px] font-semibold">Objection handling</h3>
      <p className="text-sm whitespace-pre-line">{project.objections || 'Nothing added yet.'}</p>
    </Modal>
  );
}

function CostSheetModal({ lead, onClose }: { lead: any; onClose: () => void }) {
  const { data } = useApi(lead.project_id ? `/projects/${lead.project_id}/units` : null);
  const [unit, setUnit] = useState('');
  const [discount, setDiscount] = useState('0');
  const { on } = useAuth();
  const units = data?.units.filter((u: any) => u.price_lakhs && !['Booked', 'Sold'].includes(u.status)) ?? [];
  return (
    <Modal title="Create cost sheet" onClose={onClose}>
      {!lead.project_id ? <Notice>Choose a project for this lead first.</Notice> : (
        <div className="space-y-3">
          <SelectField label="Unit" value={unit} onChange={(e) => setUnit(e.target.value)}>
            <option value="">{units.length ? 'Choose a unit' : 'No priced units available'}</option>
            {units.map((u: any) => <option key={u.id} value={u.id}>Tower {u.tower} · {u.number} · {u.configuration} · {lakhs(u.price_lakhs)}</option>)}
          </SelectField>
          {on('discounts') && <TextField label="Discount (%)" type="number" min="0" max="50" step="0.1" value={discount} onChange={(e) => setDiscount(e.target.value)} />}
          <div className="flex justify-end gap-2">
            <Button onClick={onClose}>Cancel</Button>
            <Button variant="primary" disabled={!unit} onClick={() => { window.open(`/leads/${lead.id}/cost-sheet?unit=${unit}&discount=${on('discounts') ? discount || 0 : 0}`, '_blank'); onClose(); }}>Open cost sheet</Button>
          </div>
        </div>
      )}
    </Modal>
  );
}

/** PAN and Aadhaar numbers. Aadhaar is checked, then only its last 4 digits are kept. Every look is logged. */
function KycNumbers({ leadId }: { leadId: number }) {
  const { data, reload } = useApi(`/leads/${leadId}/kyc`);
  const [editing, setEditing] = useState(false);
  const [f, setF] = useState({ pan: '', aadhaar: '' });
  const { busy, run } = useAction();
  if (!data) return null;
  const save = async () => {
    const body: Record<string, string> = {};
    if (f.pan.trim()) body.pan = f.pan;
    if (f.aadhaar.trim()) body.aadhaar = f.aadhaar;
    if (await run(() => api.put(`/leads/${leadId}/kyc`, body), 'KYC details saved')) { setEditing(false); setF({ pan: '', aadhaar: '' }); void reload(); }
  };
  const remove = (field: 'pan' | 'aadhaar') => run(async () => { await api.put(`/leads/${leadId}/kyc`, { [field]: null }); await reload(); }, 'Removed');
  return (
    <div className="border-b border-line px-4 pb-3">
      <dl className="space-y-1.5">
        {([['PAN', 'pan'], ['Aadhaar', 'aadhaar']] as const).map(([label, field]) => (
          <div key={field} className="flex items-center justify-between gap-2">
            <div className="min-w-0">
              <dt className="text-xs text-muted">{label}</dt>
              <dd className="font-mono text-sm whitespace-nowrap text-ink">{data[field] || '—'}</dd>
            </div>
            {data[field] && <Button size="sm" variant="ghost" onClick={() => remove(field)}>Remove</Button>}
          </div>
        ))}
      </dl>
      {data.aadhaar_also_on.length > 0 && (
        <p className="mt-1 text-[13px] text-warn-ink">The same Aadhaar is on {data.aadhaar_also_on.map((id: number, i: number) => <span key={id}>{i ? ', ' : ''}<Link className="underline" to={`/leads/${id}`}>lead {id}</Link></span>)}.</p>
      )}
      {editing ? (
        <div className="mt-2 space-y-2">
          <Input aria-label="PAN" placeholder="PAN, e.g. ABCPE1234F" maxLength={10} className="uppercase" value={f.pan} onChange={(e) => setF({ ...f, pan: e.target.value })} />
          <Input aria-label="Aadhaar number" placeholder="Aadhaar, 12 digits" inputMode="numeric" maxLength={14} autoComplete="off" value={f.aadhaar} onChange={(e) => setF({ ...f, aadhaar: e.target.value })} />
          <p className="text-xs text-muted">Only the last 4 Aadhaar digits are kept. Leave a box empty to keep what is saved.</p>
          <div className="flex gap-2"><Button size="sm" variant="primary" busy={busy} onClick={save}>Save</Button><Button size="sm" onClick={() => setEditing(false)}>Cancel</Button></div>
        </div>
      ) : <Button size="sm" className="mt-2" onClick={() => setEditing(true)}>Add or change</Button>}
    </div>
  );
}

function DocumentRow({ d, onOpen, children }: { d: any; onOpen?: () => void; children: ReactNode }) {
  const link = useCardLink({ onOpen, label: `Open ${d.type}, ${d.filename ?? ''}`, disabled: !onOpen });
  return <li {...link} className={cx(link.className, 'px-4 py-2', onOpen && 'pr-8')}>{children}</li>;
}

function Documents({ leadId, documents, onChange }: { leadId: number; documents: any[]; onChange: () => void }) {
  const { can, on, user } = useAuth();
  const [removing, setRemoving] = useState<any>(null);
  const [type, setType] = useState<string>(DOCUMENT_TYPES[0]);
  const input = useRef<HTMLInputElement>(null);
  const { busy, run } = useAction();
  const upload = async (file?: File) => {
    if (!file) return;
    await run(() => api.upload(`/leads/${leadId}/documents?type=${encodeURIComponent(type)}&name=${encodeURIComponent(file.name)}`, file), 'Document uploaded');
    if (input.current) input.current.value = '';
    onChange();
  };
  const review = async (id: number, status: string) => {
    await run(() => api.post(`/documents/${id}/review`, { status }));
    onChange();
  };
  const toDrive = async (id: number) => {
    await run(() => api.post(`/documents/${id}/drive`), 'Copied to Google Drive');
    onChange();
  };
  const { openFile, viewer } = useFileViewer();
  // The viewer opens the same logged view address as before; only people with KYC permission are offered it.
  const docFile = (x: any) => ({ url: `/api/documents/${x.id}/file`, name: x.filename || x.type });
  const openDoc = (d: any) => { if (!openFile(docFile(d), documents.map(docFile))) downloadFile(docFile(d)); };
  // Two switches: "KYC documents" for the files, "KYC number checks" for PAN and Aadhaar numbers.
  const files = on('kyc_docs');
  const numbers = on('kyc') && can('kyc.view');
  if (!files && !numbers) return null;
  return (
    <Card>
      <CardHeader tone="muted" icon={<FolderOpen size={16} />} title={files ? 'KYC and documents' : 'KYC numbers'} hint={files ? 'Stored encrypted. PDF, JPG or PNG, up to 10 MB.' : undefined} />
      {numbers && <KycNumbers leadId={leadId} />}
      {files && <>
      <div className="flex gap-2 px-4 pb-3">
        <Select aria-label="Document type" value={type} onChange={(e) => setType(e.target.value)}>{DOCUMENT_TYPES.map((t) => <option key={t}>{t}</option>)}</Select>
        <input ref={input} type="file" accept=".pdf,.jpg,.jpeg,.png" className="hidden" aria-label="Choose a document" onChange={(e) => upload(e.target.files?.[0])} />
        <Button busy={busy} onClick={() => input.current?.click()}><Upload size={15} />Upload</Button>
      </div>
      <ul className="divide-y divide-line border-t border-line">
        {documents.map((d) => (
          <DocumentRow key={d.id} d={d} onOpen={can('kyc.view') ? () => openDoc(d) : undefined}>
              <div className="flex items-center justify-between gap-2">
                {can('kyc.view')
                  ? <span className="min-w-0 truncate text-sm font-medium text-ink"><FileText size={13} className="mr-1 inline" />{d.type}</span>
                  : <span className="min-w-0 truncate text-sm font-medium text-ink" title="You do not have permission to open KYC documents">{d.type}</span>}
                <Badge tone={d.status === 'verified' ? 'green' : d.status === 'rejected' ? 'red' : 'amber'}>{d.status}</Badge>
              </div>
              <p className="truncate text-xs text-muted">{d.filename} · {d.uploaded_by_name}{d.in_drive ? ' · In Drive' : ''}</p>
              <div className="mt-1 flex gap-1.5">
                {d.status === 'pending' && can('booking.manage') && (
                  <>
                    <Button size="sm" onClick={() => review(d.id, 'verified')}>Verify</Button>
                    <Button size="sm" onClick={() => review(d.id, 'rejected')}>Reject</Button>
                  </>
                )}
                {!d.in_drive && <Button size="sm" variant="ghost" onClick={() => toDrive(d.id)}><HardDriveUpload size={14} />Drive</Button>}
                {user!.role === 'admin' && <EraseButton label="Delete file" onClick={() => setRemoving(d)} />}
              </div>
          </DocumentRow>
        ))}
      </ul>
      </>}
      {viewer}
      {removing && (
        <ConfirmErase title={`Delete ${removing.type}`} actionLabel="Delete file" onClose={() => setRemoving(null)} onDone={() => { setRemoving(null); onChange(); }}
          action={() => api.del(`/erase/documents/${removing.id}`)}>
          <p className="text-ink">"{removing.filename}" is deleted from the server's disk and from this customer's record. The customer is kept.</p>
        </ConfirmErase>
      )}
    </Card>
  );
}

function PartnerCard({ lead, onChange }: { lead: any; onChange: () => void }) {
  const { can, on } = useAuth();
  const allowed = can('partner.manage');
  const { data } = useApi(allowed ? '/partners' : null);
  const { run } = useAction();
  // Channel partners switched off: the partner card is hidden. The link to the partner is kept.
  if (!on('partners') || (!allowed && !lead.partner_name)) return null;
  const set = async (value: string) => {
    await run(() => api.post(`/leads/${lead.id}/partner`, { partner_id: value ? Number(value) : null }), 'Partner updated');
    onChange();
  };
  return (
    <Card className="px-4 py-3">
      <h2 className="mb-2 flex items-center gap-2 text-[15px] font-semibold"><IconChip icon={<Handshake size={16} />} tone="muted" size="sm" />Channel partner</h2>
      {allowed
        ? <Select aria-label="Channel partner" value={lead.partner_id ?? ''} onChange={(e) => set(e.target.value)}>
            <option value="">None</option>
            {data?.partners.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
          </Select>
        : <p className="text-sm">{lead.partner_name}</p>}
    </Card>
  );
}

function StageSelect({ lead, onChange, ask }: { lead: any; onChange: () => void; ask?: () => Promise<Who | null> }) {
  const { data: directory } = useApi('/directory');
  const [pendingLost, setPendingLost] = useState<Who | null>(null);
  const [reason, setReason] = useState<string>(LOST_REASONS[0]);
  const { busy, run } = useAction();
  const change = async (stage: string) => {
    const who = ask ? await ask() : {};
    if (!who) return;
    if (stage === 'Lost') return setPendingLost(who);
    await save(stage, who);
  };
  const save = async (stage: string, who: Who, lost_reason?: string) => {
    await run(() => api.post(`/leads/${lead.id}/stage`, { stage, lost_reason, ...whoBody(who) }));
    setPendingLost(null);
    onChange();
  };
  return (
    <>
      <Select aria-label="Stage" className="w-auto min-w-44 font-medium max-sm:h-11" value={lead.stage} onChange={(e) => change(e.target.value)}>
        {[...STAGES, ...(directory?.customStages ?? [])].map((s: string) => <option key={s} disabled={s === 'Booked'}>{s}</option>)}
      </Select>
      {pendingLost && (
        <Modal title={pendingLost.part ? `Why is it lost for ${pendingLost.part.name}?` : 'Why was this lead lost?'} onClose={() => setPendingLost(null)}>
          <SelectField label="Reason" value={reason} onChange={(e) => setReason(e.target.value)}>
            {LOST_REASONS.map((r) => <option key={r}>{r}</option>)}
          </SelectField>
          <div className="mt-3 flex justify-end gap-2"><Button onClick={() => setPendingLost(null)}>Cancel</Button><Button variant="primary" busy={busy} onClick={() => save('Lost', pendingLost, reason)}>Mark lost</Button></div>
        </Modal>
      )}
    </>
  );
}

/**
 * How far the deal has come: one bar per stage, filled up to today. On a wide screen each bar is a button that moves the lead
 * there; on a phone the bars are only a picture and the stage box beside them makes the change, so nothing is tapped by mistake.
 */
function StageTrack({ stage, busy, onPick }: { stage: string; busy: boolean; onPick?: (i: number) => void }) {
  const at = (BOARD_STAGES as readonly string[]).indexOf(stage);
  if (at < 0) {
    return onPick
      ? <p className="text-sm text-muted">This lead is outside the usual stages. Pick a stage to bring it back.</p>
      : <p className="text-sm text-muted"><span className="font-semibold text-ink max-sm:hidden">{stage}. </span>This lead is outside the usual stages.</p>;
  }
  return (
    <ol className="flex gap-1.5 max-sm:gap-1" aria-label={`Stage ${at + 1} of ${BOARD_STAGES.length}: ${stage}`}>
      {BOARD_STAGES.map((s, i) => {
        const now = i === at;
        const body = (
          <>
            <span className="block h-1.5 overflow-hidden rounded-full bg-line">
              {i <= at && <span className={cx('scale-x block size-full rounded-full', stage === 'Booked' ? 'bg-ok' : 'bg-brand', !now && 'opacity-60')} style={{ animationDuration: '260ms', animationDelay: `${i * 40}ms` }} />}
            </span>
            <span className={cx('mt-1.5 flex items-center gap-1 text-xs leading-tight max-sm:hidden', now ? 'font-semibold text-ink' : i < at ? 'text-body' : 'text-muted')}>
              <span>{s}{i < at && <span className="sr-only"> done</span>}</span>
            </span>
          </>
        );
        return (
          <li key={s} className="min-w-0 flex-1" aria-current={now ? 'step' : undefined}>
            {onPick
              ? <><button type="button" disabled={busy || s === 'Booked'} title={now ? `Now: ${s}` : s === 'Booked' ? 'A booking sets this stage' : `Move to ${s}`} onClick={() => onPick(i)} className="-my-1.5 block min-h-11 w-full rounded-lg px-0.5 py-2 text-left hover:not-disabled:bg-surface-2 max-sm:hidden">{body}</button><span className="block sm:hidden">{body}</span></>
              : body}
          </li>
        );
      })}
    </ol>
  );
}

/** One key number in the lead header. */
function Fact({ label, value, hint, title }: { label: string; value: ReactNode; hint?: string; title?: string }) {
  return (
    <div className="min-w-0" title={title}>
      <dt className="text-[13px] text-muted">{label}</dt>
      <dd className="num truncate text-[22px] leading-tight font-bold tracking-[-0.02em] text-ink max-sm:text-lg">{value}</dd>
      {hint && <dd className="truncate text-[13px] text-muted">{hint}</dd>}
    </div>
  );
}

const Info = ({ label, children }: { label: string; children: ReactNode }) => (
  <div className="flex justify-between gap-4 py-1.5 text-sm"><dt className="text-muted">{label}</dt><dd className="text-right font-medium text-ink">{children || '—'}</dd></div>
);

function MatchingHomes({ leadId }: { leadId: number }) {
  const { on } = useAuth();
  const { data } = useApi(on('projects') ? `/leads/${leadId}/matches` : null, ['leads', 'inventory']);
  if (!data?.homes.length) return null;
  return (
    <Card>
      <CardHeader tone="muted" icon={<MapPin size={16} />} title="Matching homes" hint={`${data.total} available ${data.total === 1 ? 'home fits' : 'homes fit'} this requirement`} />
      <ul className="divide-y divide-line">
        {data.homes.map((h: any) => (
          <li key={h.id}>
            <Link to={`/projects/${h.project_id}`} className="block px-4 py-2 hover:bg-surface-2">
              <span className="flex justify-between gap-2 text-sm"><span className="font-medium text-ink">{h.project_name}</span><Badge tone={h.score >= 80 ? 'green' : 'brand'}>{h.score}% match</Badge></span>
              <span className="block text-xs text-muted">{h.configuration} · Tower {h.tower} · {lakhs(h.price_lakhs)}</span>
              <span className="block text-xs text-muted">{h.reasons.join(' · ')}</span>
            </Link>
          </li>
        ))}
      </ul>
    </Card>
  );
}

export default function LeadDetail() {
  const id = Number(useParams().id);
  const { user, aiEnabled, can, on, telephonyLive, demoMode } = useAuth();
  const { data, error, loading, reload } = useApi(`/leads/${id}`, ['leads', 'inbox', 'visits', 'approvals']);
  const [modal, setModal] = useState<'call' | 'task' | 'visit' | 'handoff' | 'book' | 'cost' | 'edit' | 'script' | null>(null);
  const { data: next, reload: reloadNext } = useApi(`/leads/${id}/next-action`, ['leads', 'inbox', 'visits']);
  const [note, setNote] = useState('');
  const [managerNote, setManagerNote] = useState('');
  const catalog = useLabels();
  const [aiSummary, setAiSummary] = useState('');
  const { busy, run } = useAction();
  const ai = useAction();
  const askConfirm = useConfirm();
  const { busy: checking, callLead } = useCallCheck();
  const toast = useToast();
  // True from pressing Call until the call's result is saved or the window is closed, so others see "on a call".
  const [calling, setCalling] = useState(false);
  const live = usePresence(id, calling);
  const [flagModal, setFlagModal] = useState<'team' | 'duplicate' | null>(null);
  // Who works this lead. The server answers admins, and managers whose own people are on it; for anyone else it is "not found".
  const { data: people, reload: reloadPeople } = useApi<PeoplePage>(isManager(user!.role) ? `/leads/${id}/people` : null, ['leads', 'visits']);
  const { ask, dialog: whoseDialog } = useWhose();
  const [who, setWho] = useState<Who>({});
  const [sharing, setSharing] = useState(false);
  const [params, setParams] = useSearchParams();

  if (loading) return <Spinner shape="detail" />;
  if (error || !data) return <Page><ErrorNote>{error || 'Lead not found.'}</ErrorNote></Page>;
  const { lead, project, timeline, tasks, visits, approvals, documents, booking } = data;
  const leader = isManager(user!.role);
  const team = people?.lead.id === id ? people : null;
  /** An admin on a lead that several people work. Its stage, score and labels are then a summary of theirs. */
  const summary = user!.role === 'admin' && Boolean(lead.shared);
  // A manager with one person of theirs on it reads that person's work below, as on any lead. A tab for one would show that the lead is shared.
  const showPeople = Boolean(team) && (user!.role === 'admin' ? summary || Boolean(data.can_share) : team!.people.length > 1);
  const view = !showPeople ? 'lead' : params.get('view') === 'people' || params.get('view') === 'lead' ? params.get('view')! : summary ? 'people' : 'lead';
  const setView = (v: 'people' | 'lead') => setParams((cur) => { const n = new URLSearchParams(cur); n.set('view', v); if (v === 'lead') n.delete('person'); return n; }, { replace: true });
  // A change on a shared lead first asks whose part it is for. On a lead with one owner nothing is asked.
  // Nor is a manager asked when only one person of theirs is on it: the change goes to that person, as on any lead.
  const only = user!.role !== 'admin' && team?.people.length === 1 ? team.people[0] : null;
  const choices = summary || (user!.role !== 'admin' && team) ? team?.people ?? [] : null;
  const whose = (title: string, o: { none?: string; allowClosed?: boolean } = {}): Promise<Who | null> => (
    only ? Promise.resolve({ person_id: only.user_id, part: only }) : choices?.length ? ask({ title, people: choices, first: Number(params.get('person')) || null, ...o }) : Promise.resolve({})
  );
  const askWhose = choices?.length ? () => whose('Whose part?') : undefined;
  /** Opens a window for one person's part, on their own project. */
  const openFor = async (name: 'task' | 'visit' | 'handoff' | 'book' | 'cost', title: string) => {
    const w = await whose(title);
    if (w) { setWho(w); setModal(name); }
  };
  const partOf = who.part ? { ...lead, project_id: who.part.project?.id ?? lead.project_id } : lead;
  const addManagerNote = async () => {
    if (await run(() => api.post(`/leads/${id}/manager-note`, { body: managerNote }), 'Manager note added')) { setManagerNote(''); void reload(); }
  };
  const buyer: Record<string, string> = JSON.parse(lead.profile || '{}');
  const close = () => { setModal(null); setWho({}); setCalling(false); void reload(); void reloadNext(); void reloadPeople(); };
  const readOnly = isViewOnly(user!.role);
  const language = LANGUAGES.find((l) => l.code === lead.language)?.label;
  const canHandoff = isManager(user!.role) || (user!.role === 'telecaller' && lead.owner_id === user!.id);
  // Booking needs Bookings switched on; anyone but an admin also needs Approvals, because their booking goes for approval.
  const canBook = can('unit.book') && on('bookings') && (user!.role === 'admin' || on('approvals'));

  // Key facts, all from what is already loaded on this page.
  const sinceDays = (when?: string | null) => (when ? Math.max(0, Math.floor((Date.now() - new Date(when.includes('T') || when.endsWith('Z') ? when : `${when.replace(' ', 'T')}Z`).getTime()) / 86400000)) : null);
  const step = nextOpenStep(tasks, visits);
  const lastActivity = lead.last_activity_at ?? timeline[0]?.created_at;
  const stageSince = sinceDays((timeline.find((t: any) => t.type === 'stage') ?? lead).created_at);
  const callCount = summary && team ? [...team.people, ...team.earlier].reduce((n, p) => n + p.calls, 0) : timeline.filter((t: any) => ['call', 'phone_call'].includes(t.type)).length;
  const pickStage = async (i: number) => {
    const stage = BOARD_STAGES[i];
    if ((stage === lead.stage && !choices) || stage === 'Booked') return;
    const w = await whose(`Move to ${stage}: whose part?`);
    if (!w) return;
    await run(() => api.post(`/leads/${id}/stage`, { stage, ...whoBody(w) }));
    void reload();
  };

  const addNote = async () => {
    const w = await whose('Who may read this note?', { none: user!.role === 'admin' ? 'Admins only' : 'Keep it on my own work', allowClosed: true });
    if (w && await run(() => postOrQueue(`/leads/${id}/note`, { body: note, ...whoBody(w) }))) { setNote(''); void reload(); }
  };
  // Warns first if someone else called in the last 30 minutes, is on a call now, or the lead is someone else's.
  // "On a call" is shown to others only while the call is really being placed, and cleared again if it fails.
  const startCall = async () => {
    const placed = await callLead(id, async () => {
      setCalling(true);
      try { await placeCall(id, lead.phone); } catch (e) { setCalling(false); throw e; }
    });
    if (placed) setModal('call');
  };
  const officeCall = async () => {
    const placed = await callLead(id, async () => {
      setCalling(true);
      try { await api.post(`/leads/${id}/dial`); } catch (e) { setCalling(false); throw e; }
    });
    if (placed) { toast('Your phone will ring first, then the customer'); setModal('call'); }
  };
  const othersViewing = (live ?? []).filter((p) => p.mode === 'viewing');
  const saveToGoogle = () => run(() => api.post(`/leads/${id}/google-contact`), 'Saved to Google Contacts');
  const toggleDnc = async () => {
    const w = await whose('Do not contact: whose part?', { allowClosed: true });
    if (!w) return;
    // For one person's part the button turns that part over, not the lead.
    const marked = w.part ? w.part.status !== 'active' : Boolean(lead.do_not_contact);
    await run(() => api.patch(`/leads/${id}`, { do_not_contact: !marked, ...whoBody(w) }));
    void reload();
  };
  const summarize = async () => {
    const r = await ai.run(() => api.post(`/leads/${id}/ai/summary`));
    if (r) setAiSummary(r.text);
  };
  const finishTask = async (taskId: number) => {
    await run(() => api.post(`/tasks/${taskId}/complete`));
    void reload();
  };

  const canCall = !lead.phone_masked && !lead.do_not_contact;
  const canOffice = (telephonyLive || demoMode) && can('call.office') && !lead.do_not_contact;
  // The next action is the loudest button. When the next step is a WhatsApp reply, or this person cannot be called, that is WhatsApp; otherwise it is the call.
  const replyFirst = /whatsapp|template/i.test(next?.action ?? '') || (!canCall && !canOffice);
  const officeIsMain = !canCall && canOffice;
  const big = 'h-12 w-full text-[15px] font-semibold max-sm:h-12';
  const tile = 'max-sm:h-14 max-sm:flex-col max-sm:gap-0.5 max-sm:rounded-2xl max-sm:px-1 max-sm:text-xs';
  const moreItems = [
    ...(canOffice && !officeIsMain ? [{ section: 'Contact', label: 'Call on the office line', icon: <PhoneCall size={16} />, onClick: officeCall, disabled: busy || checking }] : []),
    ...(canCall ? [{ section: 'Contact', label: 'SMS', icon: <MessageSquareText size={16} />, href: smsLink(lead.phone, lead.name), onClick: () => void api.post(`/leads/${id}/touch`, { channel: 'sms' }) }] : []),
    ...(lead.email && !lead.do_not_contact ? [{ section: 'Contact', label: 'Email', icon: <Mail size={16} />, href: emailLink(lead.email), onClick: () => void api.post(`/leads/${id}/touch`, { channel: 'email' }) }] : []),
    ...(project ? [{ section: 'Contact', label: 'Call script', icon: <ClipboardList size={16} />, onClick: () => setModal('script') }] : []),
    ...(on('projects') ? [{ section: 'Deal', label: 'Cost sheet', icon: <IndianRupee size={16} />, onClick: () => void openFor('cost', 'Cost sheet: whose project?') }] : []),
    ...(canBook && lead.stage !== 'Booked' ? [{ section: 'Deal', label: 'Booking', icon: <FileText size={16} />, onClick: () => void openFor('book', 'Booking: who gets the credit?') }] : []),
    ...(booking ? [{ section: 'Deal', label: 'View booking', icon: <FileText size={16} />, to: '/bookings' }] : []),
    ...(canHandoff ? [{ section: 'Lead', label: 'Hand off', icon: <ArrowRightLeft size={16} />, onClick: () => void openFor('handoff', 'Hand off: whose part?') }] : []),
    ...(data.can_share && !summary ? [{ section: 'Lead', label: 'Share with several people', icon: <Users size={16} />, onClick: () => setSharing(true) }] : []),
    { section: 'Lead', label: 'Edit requirement', icon: <Pencil size={16} />, onClick: () => setModal('edit') },
  ];
  const labels = lead.labels as string[];
  const score = Number(lead.score) || 0;

  return (
    <Page>
      <Link to="/leads" className="-ml-1 mb-1 inline-flex min-h-9 items-center gap-0.5 rounded-lg pr-2 text-[13px] font-medium text-muted hover:text-ink max-sm:min-h-11"><ChevronLeft size={16} />Leads</Link>

      <LiveBanner live={live ?? undefined} together={Boolean(summary)} />
      {!!lead.do_not_contact && !(summary && view === 'people') && <div className="mb-3"><Notice>Do not contact: calls and messages are blocked for this person.</Notice></div>}
      {lead.wa_opted_out_at && <div className="mb-3"><Notice>This person opted out of WhatsApp. No messages can be sent.</Notice></div>}

      <Card className="mb-4">
        <div className="flex flex-wrap items-start justify-between gap-x-6 gap-y-4 px-5 pt-5 pb-4 max-sm:px-4 max-sm:pt-4">
          <div className="flex min-w-0 flex-1 basis-80 items-start gap-4 max-sm:basis-full max-sm:gap-3.5">
            <span className="text-center" title={lead.score_reason ? `Score reason: ${lead.score_reason}` : undefined}>
              <Ring value={score} size={68} stroke={6} label="Lead score" tone={lead.temperature === 'Hot' ? 'danger' : lead.temperature === 'Warm' ? 'gold' : 'muted'}>
                <span className="text-xl font-bold text-ink"><CountUp value={score} duration={320} /></span>
              </Ring>
              <span className="mt-0.5 block text-xs text-muted">Score</span>
            </span>
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1">
                <h1 className="page-title text-[28px] leading-tight font-bold break-words max-sm:text-[23px]">{lead.name}</h1>
                <TempBadge value={lead.temperature} score={lead.score} />
                {summary && team && <button type="button" onClick={() => setView('people')} className="rounded-full max-sm:-my-2 max-sm:py-2"><Badge tone="info"><Users size={12} />Shared, {team.people.length} {team.people.length === 1 ? 'person' : 'people'}</Badge></button>}
              </div>
              <p className="mt-0.5 text-[15px]"><span className="num font-semibold whitespace-nowrap text-ink">{prettyPhone(lead.phone)}</span>{lead.email && <span className="break-all text-muted"> · {lead.email}</span>}<span className="text-muted"> · {lead.source}</span></p>
              <div className="mt-2 flex flex-wrap items-center gap-1.5">
                {data.protection && <span title="This lead keeps its owner. Only a manager can move it, with a reason."><Badge tone="amber"><ShieldCheck size={12} />Protected: {data.protection}</Badge></span>}
                {lead.sentiment && <Badge tone={lead.sentiment === 'positive' ? 'green' : lead.sentiment === 'negative' ? 'red' : 'neutral'}><span className="capitalize">{lead.sentiment}</span></Badge>}
                {lead.intent && lead.intent !== 'general' && <Badge>Asked about {lead.intent}</Badge>}
                {language && <Badge>{language}</Badge>}
                {labels.map((l) => <LabelChip key={l} name={l} catalog={catalog} />)}
                <FlagChips flags={summary && data.flags ? { ...data.flags, callers: [] } : data.flags} onTeam={() => setFlagModal('team')} onDuplicate={() => setFlagModal('duplicate')} />
                {!readOnly && <LabelButton leadId={id} labels={labels} onChange={reload} ask={askWhose} />}
              </div>
              {lead.score_reason && <p className="mt-2 text-[13px] text-muted max-sm:hidden">Score reason: {lead.score_reason}</p>}
            </div>
          </div>

          {!readOnly && (
            <div className="space-y-2 max-sm:w-full">
              <div className={cx('grid gap-2', canCall || officeIsMain ? 'grid-cols-2' : 'grid-cols-1')}>
                {canCall && <Button variant={replyFirst ? 'secondary' : 'primary'} className={big} busy={checking} onClick={startCall}><Phone size={18} />Call</Button>}
                {officeIsMain && <Button variant={replyFirst ? 'secondary' : 'primary'} className={big} busy={busy || checking} onClick={officeCall}><PhoneCall size={18} />Office line</Button>}
                <LinkButton to={`/inbox/${id}`} variant={replyFirst ? 'whatsapp' : 'secondary'} className={big}><MessageCircle size={18} className={replyFirst ? undefined : 'text-ok'} />WhatsApp</LinkButton>
              </div>
              {/* On a phone these become small tiles, the icon over the word, so all of them fit in one row. */}
              <div className="flex gap-2 max-sm:grid max-sm:auto-cols-fr max-sm:grid-flow-col">
                <Button className={tile} onClick={() => setModal('call')}><ClipboardList size={16} />Log call</Button>
                <Button className={tile} onClick={() => void openFor('task', 'Follow-up: whose part?')}><AlarmClock size={16} />Follow-up</Button>
                {on('visits') && <Button className={tile} onClick={() => void openFor('visit', 'Site visit: whose part?')}><CalendarPlus size={16} />Site visit</Button>}
                <Menu label="More lead actions" className={cx(tile, 'max-sm:[&>svg:last-child]:hidden')} icon={<Ellipsis size={16} className="sm:hidden" />} items={moreItems}>More</Menu>
              </div>
            </div>
          )}
        </div>

        {/* The cards in People say what is next for each person, so it is not said twice. */}
        {view !== 'people' && (next || step) && (
          <div className={cx('mx-5 grid gap-2 max-sm:mx-4', next && step && 'lg:grid-cols-2')}>
            {next && (
              <div className="flex items-center gap-3 rounded-2xl bg-brand-soft px-4 py-3">
                <Sparkles size={18} className="shrink-0 text-brand-ink max-sm:hidden" aria-hidden="true" />
                <div className="min-w-0 flex-1">
                  <p className="text-xs font-medium text-brand-ink">Next step</p>
                  <p className="text-[15px] leading-snug font-semibold text-ink">{next.action}</p>
                  <p className="text-[13px] text-body">{next.reason}</p>
                </div>
                {on('ai') && <Button size="sm" onClick={() => openAssistant('What should I say to this customer next?')}>Ask AI</Button>}
              </div>
            )}
            {step && (
              <div className={cx('flex items-center gap-3 rounded-2xl px-4 py-3', 'bg-surface-2')} aria-label="Next follow-up" role="group">
                {step.kind === 'visit' ? <CalendarCheck size={18} className="shrink-0 text-muted max-sm:hidden" aria-hidden="true" /> : <AlarmClock size={18} className={cx('shrink-0 max-sm:hidden', step.when.tone === 'danger' ? 'text-danger-ink' : 'text-muted')} aria-hidden="true" />}
                <div className="min-w-0 flex-1">
                  <p className={cx('text-xs font-medium', step.when.tone === 'danger' ? 'text-danger-ink' : 'text-muted')}>{step.kind === 'visit' ? 'Next site visit' : 'Next follow-up'}</p>
                  <p className="text-[15px] leading-snug font-semibold text-ink">{step.text} <span className={cx('num whitespace-nowrap', step.when.tone === 'danger' ? 'text-danger-ink' : step.when.tone === 'warn' ? 'text-warn-ink' : 'text-body')}>{step.when.text}</span></p>
                  <p className="text-[13px] text-body">{summary && step.owner ? `${step.owner} · ` : ''}{dateTime(step.at)}{step.notes ? ` · ${step.notes}` : ''}</p>
                </div>
                {!readOnly && step.taskId != null && <Button size="sm" busy={busy} onClick={() => finishTask(step.taskId!)}><Check size={15} />Mark done</Button>}
              </div>
            )}
          </div>
        )}

        <dl className={cx('grid grid-cols-4 gap-4 px-5 py-4 max-sm:grid-cols-2 max-sm:gap-x-4 max-sm:gap-y-3 max-sm:px-4', view === 'people' && 'pt-1 max-sm:hidden')}>
          <Fact label="Budget" value={lakhs(lead.budget_lakhs)} hint={[lead.configuration, project?.name].filter(Boolean).join(' · ') || 'No project yet'} title={project?.name} />
          <Fact label="In this stage" value={stageSince == null ? 'Not known' : stageSince === 0 ? 'Today' : `${stageSince} ${stageSince === 1 ? 'day' : 'days'}`} hint={callCount ? `${callCount} ${callCount === 1 ? 'call' : 'calls'} so far` : undefined} />
          <Fact label="Last activity" value={lastActivity ? ago(lastActivity) : 'None yet'} hint={summary && team ? `${team.people.length} ${team.people.length === 1 ? 'person' : 'people'} on it` : lead.owner_name ? `With ${lead.owner_name}` : 'Unassigned'} />
          <Fact label="Site visits" value={<CountUp value={visits.length} duration={320} />} hint={step ? undefined : 'No follow-up set'} />
        </dl>

        <div className="flex items-center gap-x-5 gap-y-3 border-t border-line px-5 py-3.5 max-sm:flex-wrap max-sm:px-4">
          <div className="min-w-0 flex-1 max-sm:order-last max-sm:basis-full"><StageTrack stage={lead.stage} busy={busy} onPick={readOnly ? undefined : (i) => void pickStage(i)} /></div>
          {!readOnly
            ? <div className="flex shrink-0 items-center gap-2 max-sm:w-full max-sm:justify-between"><span className="text-[13px] text-muted sm:hidden">Stage</span><StageSelect lead={lead} onChange={reload} ask={askWhose} /></div>
            : <span className="text-sm font-semibold text-ink sm:hidden">{lead.stage}</span>}
        </div>
      </Card>

      {showPeople && (
        <div className="mb-4"><Tabs label="Lead view" value={view as 'people' | 'lead'} onChange={setView} tabs={[{ value: 'people', label: 'People', count: team!.people.length }, { value: 'lead', label: 'Lead details' }]} /></div>
      )}
      {view === 'people' && team && (
        <Suspense fallback={<Skeleton kind="card" rows={3} />}>
          <PeopleView key={id} leadId={id} team={team} canShare={Boolean(data.can_share)} onShare={() => setSharing(true)} onChanged={() => { void reload(); void reloadPeople(); }} />
        </Suspense>
      )}

      {view === 'lead' && <div className="grid gap-4 lg:grid-cols-3">
        <div className="space-y-4 lg:col-span-2">
          {on('ai') && <Card>
            <div className="flex items-center gap-3 px-4 py-3">
              <Sparkles size={17} className="shrink-0 text-muted" aria-hidden="true" />
              <div className="min-w-0 flex-1">
                <h2 className="text-[15px] font-semibold">AI assistant</h2>
                {!aiSummary && <p className="text-[13px] text-muted">{aiEnabled ? 'A quick overview from this lead\'s own history, and the next best action.' : 'AI is off until a Claude or Gemini key is added in Settings, Integrations.'}</p>}
              </div>
              <Button size="sm" busy={ai.busy} disabled={!aiEnabled} onClick={summarize} title={aiEnabled ? undefined : 'Add a Claude or Gemini key in Settings, Integrations'}>Summarise</Button>
            </div>
            {aiSummary && <RichText text={aiSummary} className="page-in px-4 pb-3.5 text-sm text-ink" />}
          </Card>}

          <Card>
            <CardHeader tone="muted" icon={<History size={16} />} title="Activity" hint="Calls, messages, notes, visits and changes, newest first" />
            {!readOnly && othersViewing.length > 0 && (
              <p className="mx-4 mb-2 rounded-lg bg-warn-soft px-3 py-1.5 text-[13px] font-medium text-warn-ink" role="status">
                {othersViewing.map((p) => p.name).join(', ')} {othersViewing.length === 1 ? 'is' : 'are'} also here. Check new comments before writing.
              </p>
            )}
            {!readOnly && (
              <div className="flex gap-2 px-4 pb-3">
                <Textarea aria-label="Add a note" rows={1} placeholder="Add a note" value={note} onChange={(e) => setNote(e.target.value)} />
                <Button busy={busy} disabled={!note.trim()} onClick={addNote}>Add</Button>
              </div>
            )}
            {leader && (
              <div className="flex gap-2 px-4 pb-3">
                <Textarea aria-label="Add a manager note" rows={1} placeholder="Manager note, hidden from agents" value={managerNote} onChange={(e) => setManagerNote(e.target.value)} />
                <Button busy={busy} disabled={!managerNote.trim()} onClick={addManagerNote}>Add</Button>
              </div>
            )}
            <ActivityTimeline timeline={timeline} />
          </Card>

          {/* The key starts the card afresh for another lead, so one lead's open call or filters never show on the next. */}
          {!readOnly && on('calls') && <CallHistory key={id} leadId={id} numbersHidden={Boolean(lead.phone_masked)} />}
        </div>

        <div className="space-y-4">
          <Card className="px-4 pt-1 pb-3">
            <div className="-mx-4 [&>div]:pb-1"><CardHeader tone="muted" icon={<Users size={16} />} title="Requirement" action={!readOnly ? <Button size="sm" variant="ghost" onClick={() => setModal('edit')}><Pencil size={14} />Edit</Button> : undefined} /></div>
            <dl className="mt-1 divide-y divide-line">
              <Info label="Project">{project?.name}</Info>
              <Info label="Configuration">{lead.configuration}</Info>
              <Info label="Budget">{lakhs(lead.budget_lakhs)}</Info>
              <Info label="Timeline">{lead.timeline}</Info>
              <Info label={summary ? 'Main person' : 'Assigned to'}>{lead.owner_name}</Info>
              <Info label="Pre-sales">{lead.presales_name}</Info>
              {BUYER_FIELDS.map((b) => buyer[b.key] ? <Info key={b.key} label={b.label}>{buyer[b.key]}</Info> : null)}
            </dl>
            {(lead.utm_campaign || lead.adset || lead.ad || lead.form_name) && (
              <>
                <h3 className="mt-3 text-[13px] font-semibold text-muted">Lead origin</h3>
                <dl className="divide-y divide-line">
                  {lead.utm_campaign && <Info label="Campaign">{lead.utm_campaign}</Info>}
                  {lead.adset && <Info label="Ad set">{lead.adset}</Info>}
                  {lead.ad && <Info label="Ad">{lead.ad}</Info>}
                  {lead.form_name && <Info label="Form">{lead.form_name}</Info>}
                </dl>
              </>
            )}
            {project && !project.rera_number && <p className="mt-2 text-[13px] text-warn-ink">This project's MahaRERA number is missing.</p>}
          </Card>

          <ScoreCard leadId={id} canEdit={!isViewOnly(user!.role)} ask={askWhose} />

          <MatchingHomes leadId={id} />

          <Card>
            <CardHeader tone="muted" icon={<AlarmClock size={16} />} title="Follow-ups" />
            {!tasks.length && <Empty title="No follow-ups" art="calendar" />}
            <ul className="divide-y divide-line">
              {tasks.map((t: any) => (
                <li key={t.id} className="flex items-center gap-2 px-4 py-2">
                  <div className="min-w-0 flex-1">
                    <p className={t.completed_at ? 'truncate text-sm text-muted line-through' : 'truncate text-sm font-medium text-ink'}>{t.type}</p>
                    <p className={!t.completed_at && isOverdue(t.due_at) ? 'text-xs font-medium text-danger-ink' : 'text-xs text-muted'}>{dateTime(t.due_at)} · {t.owner_name}</p>
                  </div>
                  {!t.completed_at && !readOnly && <Button size="sm" onClick={() => finishTask(t.id)}>Done</Button>}
                </li>
              ))}
            </ul>
          </Card>

          {!!visits.length && (
            <Card>
              <CardHeader tone="muted" icon={<CalendarCheck size={16} />} title="Site visits" />
              <ul className="divide-y divide-line">
                {visits.map((v: any) => (
                  <li key={v.id} className="px-4 py-2 text-sm">
                    <span className="flex justify-between gap-2"><span className="font-medium text-ink">{v.project_name}</span><Badge tone={['Scheduled', 'Confirmed'].includes(v.status) ? 'brand' : ['No Show', 'Cancelled'].includes(v.status) ? 'red' : 'green'}>{v.status}</Badge></span>
                    <span className="flex justify-between gap-2 text-xs text-muted">
                      {dateTime(v.scheduled_at)}
                      {['Scheduled', 'Confirmed'].includes(v.status) && <a className="text-brand-ink hover:underline" target="_blank" rel="noreferrer" href={googleCalendarLink(`Site visit: ${lead.name}`, v.project_name, v.scheduled_at)}>Add to calendar</a>}
                    </span>
                  </li>
                ))}
              </ul>
            </Card>
          )}

          {!readOnly && <Documents leadId={id} documents={documents} onChange={reload} />}
          <PartnerCard lead={lead} onChange={reload} />

          {!!approvals.length && (
            <Card>
              <CardHeader tone="muted" icon={<IndianRupee size={16} />} title="Requests" />
              <ul className="divide-y divide-line">
                {approvals.map((a: any) => (
                  <li key={a.id} className="flex items-center justify-between gap-2 px-4 py-2 text-sm">
                    <span className="capitalize">{a.type} · {lakhs(a.amount_lakhs)}</span>
                    <Badge tone={a.status === 'approved' ? 'green' : a.status === 'rejected' ? 'red' : 'amber'}>{a.status}</Badge>
                  </li>
                ))}
              </ul>
            </Card>
          )}

          <Card className="px-4 py-3">
            <h2 className="flex items-center gap-2 text-[15px] font-semibold"><IconChip icon={<ShieldCheck size={16} />} tone="muted" size="sm" />Consent</h2>
            <p className="mt-1 flex items-start gap-1.5 text-sm">
              {lead.wa_opt_in ? <ShieldCheck size={16} className="mt-0.5 shrink-0 text-ok" /> : <ShieldAlert size={16} className="mt-0.5 shrink-0 text-muted" />}
              <span>{lead.wa_opt_in ? `WhatsApp consent: ${lead.wa_opt_in_source}` : 'No marketing consent recorded'}</span>
            </p>
            {summary && <p className="mt-2 text-[13px] text-muted">To stop one person or everyone, open People.</p>}
            {!readOnly && !summary && <Button size="sm" className="mt-2" onClick={toggleDnc}>{lead.do_not_contact ? 'Remove do not contact' : 'Mark do not contact'}</Button>}
            {!readOnly && !lead.phone_masked && (
              <div className="mt-2 flex flex-wrap gap-1.5">
                <Button size="sm" onClick={() => downloadVcard(lead)}><Contact size={14} />Save contact</Button>
                <Button size="sm" variant="ghost" onClick={saveToGoogle}>To Google</Button>
              </div>
            )}
          </Card>

          {can('lead.delete') && (
            <Card className="px-4 py-3">
              <h2 className="flex items-center gap-2 text-[15px] font-semibold"><IconChip icon={<TriangleAlert size={16} />} tone="danger" size="sm" />Danger zone</h2>
              <p className="mt-1 text-[13px] text-muted">Erasing removes this person's personal data for good.</p>
              <Button size="sm" variant="ghost" className="mt-2 text-danger-ink" onClick={async () => {
                if (await askConfirm({ title: 'Erase this person\'s personal data? This cannot be undone.', confirmLabel: 'Erase data', danger: true })) {
                  await run(() => api.post(`/leads/${id}/erase`), 'Personal data erased');
                  location.assign('/leads');
                }
              }}>Erase data</Button>
            </Card>
          )}
        </div>
      </div>}

      {whoseDialog}
      {sharing && (
        <Suspense fallback={null}>
          <ShareDialog leadIds={[id]} name={lead.name} ownerId={lead.owner_id} onClose={() => setSharing(false)} onDone={() => { setSharing(false); setView('people'); void reload(); void reloadPeople(); }} />
        </Suspense>
      )}
      {modal === 'call' && <CallModal id={id} onClose={close} />}
      {modal === 'task' && <TaskModal id={id} who={who} onClose={close} />}
      {modal === 'visit' && <VisitModal lead={partOf} who={who} onClose={close} />}
      {modal === 'handoff' && <HandoffModal id={id} who={who} onClose={close} />}
      {modal === 'book' && <BookingModal lead={partOf} who={who} onClose={close} />}
      {modal === 'cost' && <CostSheetModal lead={partOf} onClose={close} />}
      {modal === 'edit' && <EditModal lead={lead} everyone={summary} onClose={close} />}
      {modal === 'script' && project && <ScriptModal project={project} onClose={close} />}
      {flagModal === 'team' && data.flags && <TeamModal flags={data.flags} onClose={() => setFlagModal(null)} />}
      {flagModal === 'duplicate' && <DuplicateModal leadId={id} leads={data.duplicates ?? []} canMerge={can('lead.delete')} onClose={() => setFlagModal(null)} />}
    </Page>
  );
}
