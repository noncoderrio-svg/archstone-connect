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
