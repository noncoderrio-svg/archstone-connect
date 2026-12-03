// Inventory for real buildings: floor plan, flat-by-flat and bulk edits, and an upload in the format of the
// "Inventory Sheet SOLD & UNSOLD - 44 West" file, with booked and held flats never touched.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('inventory-real');
let h: Harness;
let project = 0;
const unit = (number: string) => h.db.get('SELECT * FROM units WHERE project_id = ? AND number = ?', project, number) as any;

before(async () => {
  h = await startHarness(dir);
  await h.addUser('rep', 'telecaller');
  project = h.db.run(`INSERT INTO projects(name) VALUES('44 West test')`).id as number;
});
after(() => h.stop());

test('reading the sheet: prices, statuses, types and floors', async () => {
  const inv = await import('../server/services/inventory.ts');
  assert.equal(inv.parsePriceLakhs('1,85,83,000 + Taxes'), 185.83);
  assert.equal(inv.parsePriceLakhs('1.86 Cr'), 186);
  assert.equal(inv.parsePriceLakhs('185.83'), 185.83);
  assert.equal(inv.parsePriceLakhs(''), null);
  assert.equal(inv.parseStatus('SOLD'), 'Sold');
  assert.equal(inv.parseStatus('UNSOLD'), 'Available');
  assert.equal(inv.parseStatus('Blocked'), 'Not for sale');
  assert.equal(inv.parseStatus('maybe'), null);
  assert.equal(inv.tidyType('2bhk'), '2 BHK');
  assert.equal(inv.floorOf('1506'), 15);
  assert.equal(inv.floorOf('101'), 1);
});

test('a floor plan makes every flat, with each position its own type, and skips floors', async () => {
  const r = await h.call('POST', `/api/projects/${project}/units/layout`, 'admin', {
    tower: 'A', from_floor: 1, to_floor: 3, skip_floors: [2],
    positions: [{ pos: '01', configuration: '2 BHK', saleable_sqft: 1170 }, { pos: '03', configuration: '3 BHK', saleable_sqft: 1570 }],
  });
  assert.equal(r.status, 201, JSON.stringify(r.data));
  assert.equal(r.data.created, 4, 'floors 1 and 3, two flats each');
  assert.equal(unit('103').configuration, '3 BHK');
  assert.equal(unit('301').saleable_sqft, 1170);
  assert.equal(unit('201'), undefined);
});

test('the 44 West sheet: preview first, then upload; booked and held flats are never changed', async () => {
  // 101 exists already (from the plan) and is held for a customer: the sheet must not touch it.
  const lead = h.db.run(`INSERT INTO leads(name, phone, source, temperature) VALUES('Buyer', '+919600000001', 'Website', 'Cold')`).id;
  h.db.run(`UPDATE units SET status = 'Hold', lead_id = ?, held_by = ? WHERE id = ?`, lead, h.ids.admin, unit('101').id);
  const rows = [
    { flat: '101', type: '2 BHK', saleable: '1170', status: 'UNSOLD', price: '1,85,83,000 + Taxes' },
    { flat: '102', type: '2 BHK', saleable: '1135', status: 'SOLD', price: '' },
    { flat: '103', type: '3 BHK', saleable: '1570', status: 'UNSOLD', price: '2,45,68,000 + Taxes' },
    { flat: '1506', type: '2 BHK', saleable: '1155', status: 'UNSOLD', price: '1,83,84,500 + Taxes' },
    { flat: '1506', type: '2 BHK', saleable: '1155', status: 'UNSOLD', price: '1' },
    { flat: '', type: '2 BHK', status: 'SOLD' },
    { flat: '999', type: '2 BHK', status: 'weird' },
  ];
  const preview = await h.call('POST', `/api/projects/${project}/units/import`, 'admin', { tower: 'A', rows, preview: true });
  assert.equal(preview.status, 200, JSON.stringify(preview.data));
  assert.equal(preview.data.create, 2, '102 and 1506 are new');
  assert.equal(preview.data.update, 1, '103 gets its price and area');
  assert.deepEqual(preview.data.kept.map((k: any) => k.flat), ['101']);
  assert.equal(preview.data.problems.length, 3, 'repeat, missing number, unknown status');
  assert.equal(unit('1506'), undefined, 'a preview saves nothing');

  const done = await h.call('POST', `/api/projects/${project}/units/import`, 'admin', { tower: 'A', rows, preview: false });
  assert.equal(done.status, 200);
  assert.equal(unit('1506').floor, 15);
  assert.equal(unit('1506').price_lakhs, 183.85);
  assert.equal(unit('102').status, 'Sold');
  assert.equal(unit('103').price_lakhs, 245.68);
  assert.equal(unit('101').status, 'Hold', 'the held flat is untouched');
  assert.equal(unit('101').lead_id, lead);
});

test('one flat by hand, and many at once with a price change per sq ft; held flats are left alone', async () => {
  const r = await h.call('PATCH', `/api/units/${unit('301').id}`, 'admin', { status: 'Not for sale', facing: 'East', note: 'Landowner share' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(unit('301').status, 'Not for sale');
  assert.equal((await h.call('PATCH', `/api/units/${unit('101').id}`, 'admin', { status: 'Sold' })).status, 409, 'a held flat keeps its status');
  assert.equal((await h.call('PATCH', `/api/units/${unit('103').id}`, 'rep', { price_lakhs: 1 })).status, 403);

  const ids = [unit('101').id, unit('103').id, unit('1506').id];
  const preview = await h.call('POST', `/api/projects/${project}/units/bulk`, 'admin', { ids, price_change: { mode: 'per_sqft', value: 200 }, preview: true });
  assert.equal(preview.data.changed, 2);
  assert.equal(preview.data.kept[0].flat, 'A-101');
  assert.equal(unit('103').price_lakhs, 245.68, 'a preview saves nothing');
  await h.call('POST', `/api/projects/${project}/units/bulk`, 'admin', { ids, price_change: { mode: 'per_sqft', value: 200 } });
  assert.equal(unit('103').price_lakhs, 248.82, '1570 sq ft x Rs 200 = Rs 3.14 lakh more');
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'inventory.bulk'`));
});

test('basic rate: price = rate × area, kept in step; only an admin sets prices', async () => {
  const inv = await import('../server/services/inventory.ts');
  assert.equal(inv.priceFromRate(15883, 1170), 185.83);
  assert.equal(inv.priceFromRate(15000, null, 1000), 150, 'carpet when there is no saleable');
  assert.equal(inv.priceFromRate(15000, null, null), null);
  assert.equal(inv.parseRate('Rs. 15,883 per sq ft'), 15883);
  assert.equal(inv.parseRate(''), null);

  // One flat by hand: the rate gives the price, and a new area moves it.
  const id = unit('103').id; // 3 BHK, 1570 sq ft
  assert.equal((await h.call('PATCH', `/api/units/${id}`, 'admin', { rate_psf: 16000 })).status, 200);
  assert.equal(unit('103').rate_psf, 16000);
  assert.equal(unit('103').price_lakhs, 251.2, '16000 x 1570');
  await h.call('PATCH', `/api/units/${id}`, 'admin', { saleable_sqft: 1600 });
  assert.equal(unit('103').price_lakhs, 256, 'the area changed, the price followed');
  // A typed price the rate does not give clears the rate.
  await h.call('PATCH', `/api/units/${id}`, 'admin', { price_lakhs: 250 });
  assert.equal(unit('103').price_lakhs, 250);
  assert.equal(unit('103').rate_psf, null);

  // A site head of this project edits flats but not prices or rates.
  await h.addUser('head', 'site_head', [project]);
  assert.equal((await h.call('PATCH', `/api/units/${id}`, 'head', { facing: 'West', price_lakhs: 250 })).status, 200, 'the same price is fine');
  assert.equal((await h.call('PATCH', `/api/units/${id}`, 'head', { price_lakhs: 240 })).status, 403);
  assert.equal((await h.call('PATCH', `/api/units/${id}`, 'head', { rate_psf: 15000 })).status, 403);
  const ids = [id, unit('1506').id];
  assert.equal((await h.call('POST', `/api/projects/${project}/units/bulk`, 'head', { ids, set: { rate_psf: 15000 } })).status, 403);
  assert.equal((await h.call('POST', `/api/projects/${project}/units/bulk`, 'head', { ids, price_change: { mode: 'percent', value: 5 } })).status, 403);
  assert.equal((await h.call('POST', `/api/projects/${project}/units/bulk`, 'head', { ids, set: { facing: 'North' } })).status, 200);
  assert.equal((await h.call('POST', `/api/projects/${project}/units/layout`, 'head', { tower: 'B', from_floor: 1, to_floor: 1, positions: [{ pos: '01', configuration: '2 BHK', rate_psf: 15000 }] })).status, 403);
  const before = unit('1506').price_lakhs;
  const sheet = await h.call('POST', `/api/projects/${project}/units/import`, 'head', { tower: 'A', rows: [{ flat: '1506', status: 'UNSOLD', price: '1' }], preview: false });
  assert.equal(sheet.data.prices_ignored, 1);
  assert.equal(unit('1506').price_lakhs, before, 'a site head\'s sheet does not change prices');

  // Many flats by the admin: set a rate, then raise it per sq ft; the price follows the rate.
  const set = await h.call('POST', `/api/projects/${project}/units/bulk`, 'admin', { ids, set: { rate_psf: 15000 } });
  assert.equal(set.status, 200, JSON.stringify(set.data));
  assert.equal(unit('1506').price_lakhs, 173.25, '15000 x 1155');
  await h.call('POST', `/api/projects/${project}/units/bulk`, 'admin', { ids, price_change: { mode: 'per_sqft', value: 500 } });
  assert.equal(unit('1506').rate_psf, 15500);
  assert.equal(unit('1506').price_lakhs, 179.03, '15500 x 1155');
  // A sheet with a rate and no price works the price out; the units list shows the rate.
  await h.call('POST', `/api/projects/${project}/units/import`, 'admin', { tower: 'A', rows: [{ flat: '1601', type: '2 BHK', saleable: '1000', status: 'UNSOLD', rate: '16,000' }], preview: false });
  assert.equal(unit('1601').price_lakhs, 160);
  // A sheet price that is not rate × area keeps the price and leaves the rate blank.
  const mixed = await h.call('POST', `/api/projects/${project}/units/import`, 'admin', { tower: 'A', rows: [{ flat: '1602', saleable: '1000', status: 'UNSOLD', rate: '10000', price: '105' }], preview: false });
  assert.equal(mixed.data.rate_mismatch, 1);
  assert.equal(unit('1602').price_lakhs, 105);
  assert.equal(unit('1602').rate_psf, null);

  // The price never moves on its own: a site head's new area clears the rate and keeps the price,
  // and an admin's later unrelated edit (note, status) leaves the price alone.
  const r1506 = unit('1506');
  await h.call('PATCH', `/api/units/${r1506.id}`, 'head', { saleable_sqft: 1200 });
  assert.equal(unit('1506').price_lakhs, r1506.price_lakhs);
  assert.equal(unit('1506').rate_psf, null);
  const id1601 = unit('1601').id;
  await h.call('PATCH', `/api/units/${id1601}`, 'admin', { note: 'Corner flat' });
  await h.call('POST', `/api/projects/${project}/units/bulk`, 'admin', { ids: [id1601], set: { facing: 'East' } });
  assert.equal(unit('1601').price_lakhs, 160);
  // A held flat with a rate: an admin's note edit does not re-price it.
  const lead2 = h.db.run(`INSERT INTO leads(name, phone, source, temperature) VALUES('Buyer 2', '+919600000002', 'Website', 'Cold')`).id;
  h.db.run(`UPDATE units SET status = 'Hold', lead_id = ?, held_by = ?, price_lakhs = 150 WHERE id = ?`, lead2, h.ids.admin, id1601);
  await h.call('PATCH', `/api/units/${id1601}`, 'admin', { note: 'Held, price agreed' });
  assert.equal(unit('1601').price_lakhs, 150);

  const list = await h.call('GET', `/api/projects/${project}/units`, 'rep');
  assert.equal(list.data.units.find((u: any) => u.number === '1601').rate_psf, 16000);
});
