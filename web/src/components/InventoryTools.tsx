// Inventory tools for real buildings: floor plan, inventory sheet upload, edit one flat, change many flats at once.
import { Plus, Trash2 } from 'lucide-react';
import { useState } from 'react';
import { api } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { inr, lakhs, parseCsv } from '../lib/format.ts';
import { Badge, Button, ErrorNote, IconButton, Input, Modal, Notice, Select, TextField, TextareaField, useAction } from './ui.tsx';

const n = (v: string) => (v.trim() === '' ? null : Number(v));
const STATUSES = ['Available', 'Sold', 'Not for sale'];

/** Only an admin sets prices and basic rates (the server checks this too). */
export const useCanPrice = () => useAuth().user?.role === 'admin';

/** Price in lakhs from a basic rate (₹/sq ft) and area (saleable, else carpet), as the server works it out. */
export function priceFromRate(rate: number | null | undefined, saleable?: number | null, carpet?: number | null) {
  const sqft = saleable || carpet;
  if (rate == null || !(rate > 0) || !sqft) return null;
  return Math.round((rate * sqft) / 1000) / 100;
}

/** "₹15,883 / sq ft", or the rate the price works out to when no basic rate is set ("≈ ₹15,883 / sq ft from price"). */
export function rateText(u: { rate_psf?: number | null; price_lakhs?: number | null; saleable_sqft?: number | null; carpet_sqft?: number | null }) {
  if (u.rate_psf) return `${inr(u.rate_psf)} / sq ft`;
  const sqft = u.saleable_sqft || u.carpet_sqft;
  return u.price_lakhs && sqft ? `≈ ${inr((u.price_lakhs * 100000) / sqft)} / sq ft (from price)` : '—';
}

// ---------- Floor plan ----------
type Pos = { pos: string; configuration: string; carpet: string; saleable: string; rate: string; price: string };
const blank = (i: number): Pos => ({ pos: String(i + 1).padStart(2, '0'), configuration: '2 BHK', carpet: '', saleable: '', rate: '', price: '' });

/** The flats on a typical floor (01 2 BHK, 02 2 BHK, 03 3 BHK...), made for every floor of a tower. */
export function FloorPlanModal({ projectId, onClose }: { projectId: number; onClose: () => void }) {
  const [f, setF] = useState({ tower: 'A', from: '1', to: '15', skip: '' });
  const [rows, setRows] = useState<Pos[]>(Array.from({ length: 4 }, (_, i) => blank(i)));
  const { busy, run } = useAction();
  const pricing = useCanPrice();
  const floors = Math.max(0, Number(f.to) - Number(f.from) + 1 - f.skip.split(',').filter((s) => s.trim()).length);
  const set = (i: number, patch: Partial<Pos>) => setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  const save = async () => {
    const r = await run(() => api.post(`/projects/${projectId}/units/layout`, {
      tower: f.tower, from_floor: Number(f.from), to_floor: Number(f.to),
      skip_floors: f.skip.split(',').map((s) => Number(s.trim())).filter((x) => Number.isInteger(x) && String(x) !== ''),
      positions: rows.map((r) => ({
        pos: r.pos, configuration: r.configuration, carpet_sqft: n(r.carpet), saleable_sqft: n(r.saleable),
        ...(pricing ? { rate_psf: n(r.rate), price_lakhs: n(r.rate) ? null : n(r.price) } : {}),
      })),
    }));
    if (r) { alert(`${r.created} flats added. Flats that already existed were left as they are.`); onClose(); }
  };
  return (
    <Modal title="Floor plan" onClose={onClose} wide>
      <div className="space-y-4">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          <TextField label="Tower / wing" value={f.tower} onChange={(e) => setF({ ...f, tower: e.target.value })} />
          <TextField label="From floor" type="number" min="0" value={f.from} onChange={(e) => setF({ ...f, from: e.target.value })} />
          <TextField label="To floor" type="number" min="0" value={f.to} onChange={(e) => setF({ ...f, to: e.target.value })} />
          <TextField label="Skip floors" placeholder="e.g. 13, 7" value={f.skip} onChange={(e) => setF({ ...f, skip: e.target.value })} />
        </div>
        <div>
          <p className="mb-1 text-[13px] font-medium">Flats on a typical floor</p>
          <p className="mb-2 text-xs text-muted">
            One row per flat position. Flat numbers are the floor plus the position: floor 15, position 06 is flat 1506.
            {pricing ? ' Give a basic rate (₹ per sq ft) and the price is worked out from the area, or type a price in ₹ lakhs. Excluding taxes and floor rise.' : ' Prices and basic rates are set by an admin.'}
          </p>
          <div className="space-y-2">
            {rows.map((r, i) => {
              const worked = priceFromRate(n(r.rate), n(r.saleable), n(r.carpet));
              return (
              <div key={i} className={pricing ? 'grid grid-cols-[4rem_1fr_1fr_1fr_1fr_1fr_auto] items-center gap-2' : 'grid grid-cols-[4rem_1fr_1fr_1fr_auto] items-center gap-2'}>
                <Input aria-label="Position" value={r.pos} onChange={(e) => set(i, { pos: e.target.value })} />
                <Input aria-label="Type" placeholder="2 BHK" value={r.configuration} onChange={(e) => set(i, { configuration: e.target.value })} />
                <Input aria-label="Carpet sq ft" placeholder="Carpet" type="number" value={r.carpet} onChange={(e) => set(i, { carpet: e.target.value })} />
                <Input aria-label="Saleable sq ft" placeholder="Saleable" type="number" value={r.saleable} onChange={(e) => set(i, { saleable: e.target.value })} />
                {pricing && <Input aria-label="Basic rate per sq ft" placeholder="₹ / sq ft" type="number" value={r.rate} onChange={(e) => set(i, { rate: e.target.value })} />}
                {pricing && <Input aria-label="Price lakhs" placeholder={worked != null ? String(worked) : '₹ lakhs'} title={worked != null ? `Worked out: ${lakhs(worked)}` : undefined} type="number" disabled={!!n(r.rate)} value={n(r.rate) ? '' : r.price} onChange={(e) => set(i, { price: e.target.value })} />}
                <IconButton label="Remove this flat" onClick={() => setRows(rows.filter((_, j) => j !== i))}><Trash2 size={15} /></IconButton>
              </div>
              );
            })}
          </div>
          <Button size="sm" className="mt-2" onClick={() => setRows([...rows, blank(rows.length)])}><Plus size={14} />Add a flat position</Button>
        </div>
        <Notice>{floors} floor{floors === 1 ? '' : 's'} × {rows.length} flat{rows.length === 1 ? '' : 's'} = up to {floors * rows.length} flats. Change single flats or floors afterwards (a missing flat, a bigger flat from floor 8 up).</Notice>
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} disabled={!rows.length} onClick={save}>Make flats</Button></div>
      </div>
    </Modal>
  );
}

// ---------- Upload an inventory sheet ----------
const FIELDS: { key: string; label: string; guess: RegExp; required?: boolean }[] = [
  { key: 'flat', label: 'Flat number', guess: /flat|unit|apartment|^no\.?$/i, required: true },
  { key: 'type', label: 'Type', guess: /type|bhk|config/i },
  { key: 'saleable', label: 'Saleable area', guess: /saleable|super|built/i },
  { key: 'carpet', label: 'Carpet area', guess: /carpet|rera/i },
  { key: 'status', label: 'Status', guess: /status|sold/i },
  { key: 'rate', label: 'Basic rate', guess: /rate|psf|per\s*sq/i },
  { key: 'price', label: 'Price', guess: /price|amount|package|cost|value/i },
  { key: 'floor', label: 'Floor', guess: /^floor/i },
  { key: 'facing', label: 'Facing', guess: /facing|view/i },
];

/** Upload an Excel or CSV inventory sheet: match the columns, see what would change, then save. */
export function UploadSheetModal({ projectId, onClose }: { projectId: number; onClose: () => void }) {
  const [raw, setRaw] = useState<Record<string, string>[]>([]);
  const [map, setMap] = useState<Record<string, string>>({});
  const [tower, setTower] = useState('A');
  const [preview, setPreview] = useState<any>(null);
  const [fileError, setFileError] = useState('');
  const { busy, run } = useAction();
  const pricing = useCanPrice();
  const columns = raw.length ? Object.keys(raw[0]) : [];
  const read = async (file?: File) => {
    if (!file) return;
    setFileError(''); setPreview(null);
    try {
      const parsed: Record<string, string>[] = /\.xlsx$/i.test(file.name) ? (await api.upload('/leads/parse-xlsx', file)).rows : parseCsv(await file.text());
      if (!parsed.length) throw new Error('The file has no rows under its header line.');
      const cols = Object.keys(parsed[0]);
      const guessed: Record<string, string> = {};
      for (const f of FIELDS) { const hit = cols.find((c) => f.guess.test(c) && !Object.values(guessed).includes(c)); if (hit) guessed[f.key] = hit; }
      setRaw(parsed); setMap(guessed);
    } catch (e) { setRaw([]); setFileError((e as Error).message); }
  };
  const rows = raw.map((r) => Object.fromEntries(FIELDS.filter((f) => map[f.key]).map((f) => [f.key, String(r[map[f.key]] ?? '').trim()])))
    .filter((r) => Object.values(r).some(Boolean));
  const send = (save: boolean) => run(() => api.post(`/projects/${projectId}/units/import`, { tower, rows, preview: !save }), save ? 'Inventory updated' : undefined);
  const check = async () => { const r = await send(false); if (r) setPreview(r); };
  const save = async () => { if (await send(true)) onClose(); };
  return (
    <Modal title="Upload inventory sheet" onClose={onClose} wide>
      <div className="space-y-4">
        <div className="grid gap-3 sm:grid-cols-[1fr_8rem]">
          <input type="file" accept=".csv,.xlsx" aria-label="Excel or CSV file" className="block w-full self-end text-sm" onChange={(e) => read(e.target.files?.[0])} />
          <TextField label="Tower / wing" value={tower} onChange={(e) => { setTower(e.target.value); setPreview(null); }} />
        </div>
        <p className="text-xs text-muted">Excel or CSV, one row per flat, like "Inventory Sheet SOLD &amp; UNSOLD". Prices such as "1,85,83,000 + Taxes" are read as ₹1.86 Cr. SOLD becomes Sold and UNSOLD becomes Available. A basic rate (₹ per sq ft) with no price gives price = rate × area.{!pricing && ' Prices and rates in the sheet are not used: only an admin sets them.'}</p>
        {fileError && <ErrorNote>{fileError}</ErrorNote>}
        {!!raw.length && (
          <fieldset>
            <legend className="mb-1 text-[13px] font-medium">Match the columns ({raw.length} rows)</legend>
            <div className="grid gap-2 sm:grid-cols-2">
              {FIELDS.map((f) => (
                <label key={f.key} className="flex items-center gap-2 text-sm">
                  <span className="w-28 shrink-0 text-muted">{f.label}{f.required && <span className="text-danger-ink"> *</span>}</span>
                  <Select aria-label={`Column for ${f.label}`} value={map[f.key] ?? ''} onChange={(e) => { setMap({ ...map, [f.key]: e.target.value }); setPreview(null); }}>
                    <option value="">{f.required ? 'Choose a column' : 'Not in this file'}</option>
                    {columns.map((c) => <option key={c} value={c}>{c}</option>)}
                  </Select>
                </label>
              ))}
            </div>
          </fieldset>
        )}
        {preview && (
          <div className="space-y-2 rounded-xl border border-line p-3 text-sm">
            <p className="font-medium text-ink">If you save: {preview.create} new flats, {preview.update} changed, {preview.unchanged} already right.</p>
            <p className="text-muted">{preview.available} available and {preview.sold} sold in the sheet.</p>
            {!!preview.rate_mismatch && <p className="text-muted">On {preview.rate_mismatch} rows the price is not rate × area (it may include floor rise): the sheet's price is kept and the basic rate left blank.</p>}
            {!!preview.prices_ignored && <p className="text-muted">Prices or rates on {preview.prices_ignored} rows were not used: only an admin sets them.</p>}
            {!!preview.kept.length && <p className="text-muted">Left as they are ({preview.kept.length}): {preview.kept.slice(0, 8).map((k: any) => `${k.flat} (${k.reason})`).join(', ')}{preview.kept.length > 8 ? '…' : ''}</p>}
            {!!preview.problems.length && (
              <div>
                <p className="font-medium text-danger-ink">{preview.problems.length} row{preview.problems.length === 1 ? '' : 's'} skipped:</p>
                <ul className="list-disc pl-5 text-[13px] text-muted">{preview.problems.slice(0, 10).map((p: any) => <li key={p.row}>Row {p.row}{p.flat ? ` (${p.flat})` : ''}: {p.reason}</li>)}</ul>
              </div>
            )}
          </div>
        )}
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>Cancel</Button>
          {!preview
            ? <Button variant="primary" busy={busy} disabled={!map.flat || !rows.length} onClick={check}>Check the sheet</Button>
            : <Button variant="primary" busy={busy} disabled={!preview.create && !preview.update} onClick={save}>Save to inventory</Button>}
        </div>
      </div>
    </Modal>
  );
}

// ---------- Edit one flat ----------
export function EditUnitForm({ unit, onDone, onCancel }: { unit: any; onDone: () => void; onCancel: () => void }) {
  const [f, setF] = useState({
    number: unit.number ?? '', configuration: unit.configuration ?? '', carpet: unit.carpet_sqft ?? '', saleable: unit.saleable_sqft ?? '',
    price: unit.price_lakhs ?? '', rate: unit.rate_psf ?? '', facing: unit.facing ?? '', status: STATUSES.includes(unit.status) ? unit.status : '', note: unit.note ?? '',
  });
  const { busy, run } = useAction();
  const pricing = useCanPrice();
  const s = (v: unknown) => String(v ?? '');
  const rate = n(s(f.rate));
  const worked = priceFromRate(rate, n(s(f.saleable)), n(s(f.carpet)));
  const save = async () => {
    const body: Record<string, unknown> = {
      number: s(f.number).trim(), configuration: s(f.configuration).trim(), carpet_sqft: n(s(f.carpet)), saleable_sqft: n(s(f.saleable)),
      facing: s(f.facing).trim(), note: s(f.note).trim(),
    };
    // Only an admin sends prices, and only ones they changed. With a basic rate the server works the price out from the area.
    if (pricing) {
      const rateChanged = s(f.rate) !== s(unit.rate_psf);
      if (rateChanged) body.rate_psf = rate;
      if (!rate && (rateChanged || s(f.price) !== s(unit.price_lakhs))) body.price_lakhs = n(s(f.price));
    }
    if (f.status) body.status = f.status;
    if (await run(() => api.patch(`/units/${unit.id}`, body), 'Flat saved')) onDone();
  };
  return (
    <div className="mt-4 space-y-3 border-t border-line pt-4">
      <div className="grid grid-cols-2 gap-3">
        <TextField label="Flat number" value={s(f.number)} onChange={(e) => setF({ ...f, number: e.target.value })} />
        <TextField label="Type" placeholder="2 BHK" value={s(f.configuration)} onChange={(e) => setF({ ...f, configuration: e.target.value })} />
        <TextField label="Carpet (sq ft)" type="number" value={s(f.carpet)} onChange={(e) => setF({ ...f, carpet: e.target.value })} />
        <TextField label="Saleable (sq ft)" type="number" value={s(f.saleable)} onChange={(e) => setF({ ...f, saleable: e.target.value })} />
        {pricing && <TextField label="Basic rate (₹ per sq ft)" type="number" step="1" placeholder="e.g. 15900" value={s(f.rate)} onChange={(e) => setF({ ...f, rate: e.target.value })} />}
        {pricing && (rate
          ? <div className="text-sm"><span className="mb-1 block text-[13px] font-medium">Price (₹ lakhs, excl. taxes)</span>
              <p className="py-2 font-medium text-ink">{worked != null ? `${lakhs(worked)} = ${inr(rate)} × ${n(s(f.saleable)) || n(s(f.carpet))} sq ft` : 'Add the area to work out the price'}</p></div>
          : <TextField label="Price (₹ lakhs, excl. taxes)" type="number" step="0.01" value={s(f.price)} onChange={(e) => setF({ ...f, price: e.target.value })} />)}
        <TextField label="Facing" placeholder="e.g. East, garden" value={s(f.facing)} onChange={(e) => setF({ ...f, facing: e.target.value })} />
      </div>
      {f.status !== '' || STATUSES.includes(unit.status) ? (
        <label className="block text-sm"><span className="mb-1 block text-[13px] font-medium">Status</span>
          <Select aria-label="Status" value={f.status} onChange={(e) => setF({ ...f, status: e.target.value })}>
            {STATUSES.map((x) => <option key={x}>{x}</option>)}
          </Select>
        </label>
      ) : <p className="text-[13px] text-muted">Status is {unit.status}; change it from the hold or booking.</p>}
      {!pricing && <p className="text-[13px] text-muted">Price {lakhs(unit.price_lakhs)}{unit.rate_psf ? ` at ${inr(unit.rate_psf)} / sq ft` : ''}. Only an admin changes prices and the basic rate.</p>}
      <TextareaField label="Note" rows={2} value={s(f.note)} onChange={(e) => setF({ ...f, note: e.target.value })} />
      <div className="flex justify-end gap-2"><Button onClick={onCancel}>Back</Button><Button variant="primary" busy={busy} onClick={save}>Save flat</Button></div>
    </div>
  );
}

// ---------- Change many flats ----------
/** Change the flats shown (with the page's filters), optionally only some floors: type, status, a price, or a price change. */
export function BulkEditModal({ projectId, units, onClose }: { projectId: number; units: any[]; onClose: () => void }) {
  const [f, setF] = useState({ from: '', to: '', configuration: '', status: '', price: '', rate: '', mode: '', value: '' });
  const [preview, setPreview] = useState<any>(null);
  const { busy, run } = useAction();
  const pricing = useCanPrice();
  const picked = units.filter((u) => (f.from === '' || u.floor >= Number(f.from)) && (f.to === '' || u.floor <= Number(f.to)));
  const body = (isPreview: boolean) => ({
    ids: picked.map((u) => u.id), preview: isPreview,
    set: {
      ...(f.configuration ? { configuration: f.configuration } : {}), ...(f.status ? { status: f.status } : {}),
      ...(f.price ? { price_lakhs: Number(f.price) } : {}), ...(f.rate ? { rate_psf: Number(f.rate) } : {}),
    },
    price_change: f.mode && f.value ? { mode: f.mode, value: Number(f.value) } : null,
  });
  const pricingChange = !!(f.price || f.rate || (f.mode && f.value));
  const nothing = !f.configuration && !f.status && !pricingChange;
  const check = async () => { const r = await run(() => api.post(`/projects/${projectId}/units/bulk`, body(true))); if (r) setPreview(r); };
  const save = async () => { if (await run(() => api.post(`/projects/${projectId}/units/bulk`, body(false)), 'Flats updated')) onClose(); };
  const reset = (patch: object) => { setF({ ...f, ...patch }); setPreview(null); };
  return (
    <Modal title={`Change ${picked.length} flat${picked.length === 1 ? '' : 's'}`} onClose={onClose} wide>
      <div className="space-y-4">
        <p className="text-[13px] text-muted">The flats shown with the page's filters (type, status, tower). Narrow to some floors if needed. Booked and held flats are never changed.</p>
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          <TextField label="From floor" type="number" value={f.from} onChange={(e) => reset({ from: e.target.value })} />
          <TextField label="To floor" type="number" value={f.to} onChange={(e) => reset({ to: e.target.value })} />
          <TextField label="New type" placeholder="Keep" value={f.configuration} onChange={(e) => reset({ configuration: e.target.value })} />
          <label className="block text-sm"><span className="mb-1 block text-[13px] font-medium">New status</span>
            <Select aria-label="New status" value={f.status} onChange={(e) => reset({ status: e.target.value })}><option value="">Keep</option>{STATUSES.map((x) => <option key={x}>{x}</option>)}</Select>
          </label>
        </div>
        {pricing ? (
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          <TextField label="Set basic rate (₹/sq ft)" type="number" step="1" value={f.rate} onChange={(e) => reset({ rate: e.target.value, price: '', mode: '', value: '' })} />
          <TextField label="Or set price (₹ lakhs)" type="number" step="0.01" value={f.price} onChange={(e) => reset({ price: e.target.value, rate: '', mode: '', value: '' })} />
          <label className="block text-sm"><span className="mb-1 block text-[13px] font-medium">Or change price</span>
            <Select aria-label="Price change" value={f.mode} onChange={(e) => reset({ mode: e.target.value, price: '', rate: '' })}>
              <option value="">No change</option><option value="per_sqft">₹ per sq ft (saleable)</option><option value="percent">Percent</option>
            </Select>
          </label>
          <TextField label={f.mode === 'percent' ? 'By % (e.g. 3 or -2)' : 'By ₹/sq ft (e.g. 200)'} type="number" disabled={!f.mode} value={f.value} onChange={(e) => reset({ value: e.target.value })} />
        </div>
        ) : <p className="text-[13px] text-muted">Prices and basic rates are changed by an admin.</p>}
        {pricing && <p className="text-xs text-muted">A basic rate sets price = rate × area (saleable, else carpet). Flats with a basic rate keep it in step when the price changes; setting a price by hand clears the rate.</p>}
        {preview && (
          <div className="rounded-xl border border-line p-3 text-sm">
            <p className="font-medium text-ink">{preview.changed} flats will change.{preview.kept.length ? ` ${preview.kept.length} left alone (booked or held).` : ''}{preview.no_area ? ` ${preview.no_area} have no area, so their price stays.` : ''}</p>
            {!!preview.plan.length && pricingChange && (
              <ul className="mt-1 max-h-40 overflow-y-auto text-[13px] text-muted">
                {preview.plan.slice(0, 30).map((p: any) => (
                  <li key={p.id}>{p.flat}: {lakhs(p.old_price)} → <Badge tone="brand">{lakhs(p.new_price)}</Badge>
                    {(p.old_rate || p.new_rate) ? <span> · rate {p.old_rate ? inr(p.old_rate) : '—'} → {p.new_rate ? inr(p.new_rate) : '—'}</span> : null}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>Cancel</Button>
          {!preview
            ? <Button variant="primary" busy={busy} disabled={nothing || !picked.length} onClick={check}>Check</Button>
            : <Button variant="primary" busy={busy} disabled={!preview.changed} onClick={save}>Save changes</Button>}
        </div>
      </div>
    </Modal>
  );
}
