// Project inventory for real buildings: a floor plan that makes every flat, editing flats one by one or many at once,
// and an Excel inventory upload (like "Inventory Sheet SOLD & UNSOLD - 44 West") with a preview before anything is saved.
import { all, get, run, tx } from '../db.ts';

/** Statuses a person can set by hand. Hold and Booked come only from the hold and booking flow. */
export const MANUAL_STATUSES = ['Available', 'Sold', 'Not for sale'] as const;

/** A flat the inventory tools never change: it has a booking, a hold, a customer or a booking waiting for approval. */
export function lockedReason(unitId: number) {
  const u = get<any>(
    `SELECT u.status, u.lead_id,
       EXISTS (SELECT 1 FROM bookings b WHERE b.unit_id = u.id AND b.status = 'active') AS booked,
       EXISTS (SELECT 1 FROM approvals a WHERE a.unit_id = u.id AND a.type = 'booking' AND a.status = 'pending') AS pending
     FROM units u WHERE u.id = ?`, unitId,
  );
  if (!u) return 'not found';
  if (u.booked) return 'booked in the CRM';
  if (u.pending) return 'a booking is waiting for approval';
  if (u.status === 'Hold') return 'on hold for a customer';
  if (u.status === 'Booked') return 'booked in the CRM';
  return null;
}

/** Only an admin sets prices and basic rates. Site heads can still change type, area, status, facing and notes. */
export const PRICING_ROLE = 'admin';
export const canPrice = (user: { role: string }) => user.role === PRICING_ROLE;

/** Price in lakhs from a basic rate (₹/sq ft) and the flat's area (saleable, else carpet). Null when either is missing. */
export function priceFromRate(rate: number | null | undefined, saleable: number | null | undefined, carpet?: number | null) {
  const sqft = saleable || carpet;
  if (rate == null || !(rate > 0) || !sqft) return null;
  return Math.round((rate * sqft) / 1000) / 100;
}

/** "15,883" / "Rs. 15883 per sq ft" → 15883. Empty or unreadable → null. */
export function parseRate(text: string): number | null {
  const s = String(text ?? '').toLowerCase().replace(/rs\.?|inr|₹|per\s*sq\.?\s*ft|\/\s*sq\.?\s*ft|psf/g, '').replace(/[^\d.]/g, '');
  const v = Number(s);
  return s && Number.isFinite(v) && v > 0 ? Math.round(v * 100) / 100 : null;
}

/** "1,85,83,000 + Taxes" → 185.83 (lakhs). "185.83" or "1.86 Cr" also work. Empty or unreadable → null. */
export function parsePriceLakhs(text: string): number | null {
  const s = String(text ?? '').trim().toLowerCase();
  if (!s) return null;
  const crore = /cr/.test(s);
  const lakh = /lakh|lac|\bl\b/.test(s);
  const number = Number(s.replace(/\+.*$/, '').replace(/[^\d.]/g, ''));
  if (!Number.isFinite(number) || number <= 0) return null;
  if (crore) return Math.round(number * 100 * 100) / 100;
  if (lakh || number < 100000) return Math.round(number * 100) / 100; // already in lakhs
  return Math.round((number / 100000) * 100) / 100; // rupees
}

/** SOLD / UNSOLD / BOOKED / BLOCKED... → the CRM's status. Unknown → null (reported as a problem). */
export function parseStatus(text: string): (typeof MANUAL_STATUSES)[number] | null {
  const s = String(text ?? '').trim().toLowerCase();
  if (!s || /^(unsold|available|open|vacant|for sale)$/.test(s)) return 'Available';
  if (/^(sold|booked|registered|allotted)$/.test(s)) return 'Sold';
  if (/not for sale|blocked|reserved|refuge|owner|landowner/.test(s)) return 'Not for sale';
  return null;
}

/** "2 BHK", "2bhk", "2.5 BHK", "Shop" → a tidy configuration. */
export const tidyType = (text: string) => {
  const s = String(text ?? '').trim();
  const bhk = /^(\d+(?:\.\d)?)\s*bhk$/i.exec(s);
  return bhk ? `${bhk[1]} BHK` : s.slice(0, 40);
};

/** The floor a flat number is on: 101 → 1, 1506 → 15, "G03" → 0. Null when it cannot tell. */
export function floorOf(flat: string): number | null {
  const s = String(flat ?? '').trim().toUpperCase();
  if (/^G\d+$/.test(s)) return 0;
  const n = /^(\d{3,5})$/.exec(s);
  return n ? Math.floor(Number(n[1]) / 100) : null;
}

export interface SheetRow { flat: string; type?: string; carpet?: string; saleable?: string; status?: string; price?: string; rate?: string; floor?: string; facing?: string }
type Problem = { row: number; flat: string; reason: string };

/**
 * Works out what an inventory sheet would do, and (when `apply`) does it, in one transaction. New flats are added;
 * existing ones get the sheet's type, areas, status, basic rate and price; flats booked, held or waiting for approval are
 * never touched. Without `pricing` (not an admin), prices and rates in the sheet are ignored and counted.
 */
export function importSheet(projectId: number, tower: string, rows: SheetRow[], apply: boolean, pricing = true) {
  const result = { create: 0, update: 0, unchanged: 0, kept: [] as { flat: string; reason: string }[], problems: [] as Problem[], sold: 0, available: 0, prices_ignored: 0, rate_mismatch: 0 };
  const seen = new Set<string>();
  const num = (v?: string) => { const n = Number(String(v ?? '').replace(/[^\d.]/g, '')); return Number.isFinite(n) && n > 0 ? n : null; };
  const work = () => rows.forEach((r, i) => {
    const flat = String(r.flat ?? '').trim().toUpperCase().replace(/\s+/g, '');
    const line = i + 2;
    if (!flat) return void result.problems.push({ row: line, flat: '', reason: 'No flat number' });
    if (seen.has(flat)) return void result.problems.push({ row: line, flat, reason: 'Flat number repeated in the file' });
    seen.add(flat);
    const floor = num(r.floor) ?? floorOf(flat);
    if (floor === null) return void result.problems.push({ row: line, flat, reason: 'Cannot tell the floor (add a Floor column)' });
    const status = parseStatus(r.status ?? '');
    if (!status) return void result.problems.push({ row: line, flat, reason: `Unknown status "${r.status}"` });
    let price = parsePriceLakhs(r.price ?? '');
    let rate = parseRate(r.rate ?? '');
    if (!pricing && (price != null || rate != null)) { result.prices_ignored++; price = null; rate = null; }
    const values = {
      configuration: r.type ? tidyType(r.type) : null, carpet_sqft: num(r.carpet), saleable_sqft: num(r.saleable),
      facing: r.facing ? String(r.facing).trim().slice(0, 30) : null, status,
    };
    if (status === 'Sold') result.sold++; else if (status === 'Available') result.available++;
    const existing = get<any>('SELECT * FROM units WHERE project_id = ? AND tower = ? AND number = ?', projectId, tower, flat);
    // A price and a rate that do not agree (the price may include floor rise): the sheet's price is kept, the rate left blank.
    const workedOut = priceFromRate(rate, values.saleable_sqft ?? existing?.saleable_sqft, values.carpet_sqft ?? existing?.carpet_sqft);
    if (price != null && rate != null && workedOut != null && workedOut !== price) { result.rate_mismatch++; rate = null; }
    if (!existing) {
      result.create++;
      const newPrice = price ?? priceFromRate(rate, values.saleable_sqft, values.carpet_sqft);
      if (apply) {
        run(`INSERT INTO units(project_id, tower, floor, number, configuration, carpet_sqft, saleable_sqft, price_lakhs, rate_psf, facing, status) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
          projectId, tower, floor, flat, values.configuration ?? '', values.carpet_sqft, values.saleable_sqft, newPrice, rate, values.facing ?? '', status);
      }
      return;
    }
    const locked = lockedReason(existing.id);
    if (locked) return void result.kept.push({ flat, reason: locked });
    // A blank cell keeps what the CRM has (sold flats in the sheet often have no price).
    const saleable = values.saleable_sqft ?? existing.saleable_sqft;
    const carpet = values.carpet_sqft ?? existing.carpet_sqft;
    const areaChanged = String(saleable ?? '') !== String(existing.saleable_sqft ?? '') || String(carpet ?? '') !== String(existing.carpet_sqft ?? '');
    let nextRate = rate ?? existing.rate_psf;
    let nextPrice = price ?? priceFromRate(rate, saleable, carpet) ?? existing.price_lakhs;
    // A price from the sheet with no rate: the CRM's rate stays only if it still gives that price.
    if (price != null && rate == null && priceFromRate(nextRate, saleable, carpet) !== price) nextRate = null;
    // No price or rate in the sheet but a new area on a flat with a rate: an admin's sheet moves the price with the area;
    // anyone else's keeps the price and clears the rate, so rate and price never disagree.
    if (price == null && rate == null && nextRate != null && areaChanged) {
      if (pricing) nextPrice = priceFromRate(nextRate, saleable, carpet) ?? nextPrice; else nextRate = null;
    }
    const next = {
      configuration: values.configuration ?? existing.configuration, carpet_sqft: carpet, saleable_sqft: saleable,
      price_lakhs: nextPrice, rate_psf: nextRate, facing: values.facing ?? existing.facing, status, floor,
    };
    const changed = Object.entries(next).some(([k, v]) => String(v ?? '') !== String(existing[k] ?? ''));
    if (!changed) return void result.unchanged++;
    result.update++;
    if (apply) {
      run('UPDATE units SET configuration = ?, carpet_sqft = ?, saleable_sqft = ?, price_lakhs = ?, rate_psf = ?, facing = ?, status = ?, floor = ? WHERE id = ?',
        next.configuration, next.carpet_sqft, next.saleable_sqft, next.price_lakhs, next.rate_psf, next.facing, next.status, next.floor, existing.id);
    }
  });
  if (apply) tx(work); else work();
  return result;
}

/** Makes every flat of a tower from a typical-floor plan. Existing flats are left as they are. */
export function makeFromPlan(projectId: number, b: { tower: string; from_floor: number; to_floor: number; skip_floors: number[];
  positions: { pos: string; configuration: string; carpet_sqft?: number | null; saleable_sqft?: number | null; price_lakhs?: number | null; rate_psf?: number | null; facing?: string }[] }) {
  let created = 0;
  tx(() => {
    for (let floor = b.from_floor; floor <= b.to_floor; floor++) {
      if (b.skip_floors.includes(floor)) continue;
      for (const p of b.positions) {
        const number = `${floor === 0 ? 'G' : floor}${p.pos}`;
        // A basic rate wins over a typed price: price = rate × area.
        const price = priceFromRate(p.rate_psf, p.saleable_sqft, p.carpet_sqft) ?? p.price_lakhs ?? null;
        created += run(
          `INSERT OR IGNORE INTO units(project_id, tower, floor, number, configuration, carpet_sqft, saleable_sqft, price_lakhs, rate_psf, facing) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
          projectId, b.tower, floor, number, p.configuration, p.carpet_sqft ?? null, p.saleable_sqft ?? null, price, p.rate_psf ?? null, p.facing ?? '',
        ).changes;
      }
    }
  });
  return created;
}

/** The flats of a project that an edit may change, and the ones it must leave (booked, held, waiting). */
export function splitLocked(projectId: number, ids: number[]) {
  const units = all<{ id: number; number: string; tower: string }>(`SELECT id, number, tower FROM units WHERE project_id = ? AND id IN (${ids.map(() => '?').join(',') || 'NULL'})`, projectId, ...ids);
  const free: number[] = [];
  const kept: { flat: string; reason: string }[] = [];
  for (const u of units) {
    const why = lockedReason(u.id);
    if (why) kept.push({ flat: `${u.tower}-${u.number}`, reason: why }); else free.push(u.id);
  }
  return { free, kept, found: units.length };
}
