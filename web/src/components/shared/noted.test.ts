// Run: npx tsx --test web/src/components/shared/noted.test.ts
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { changedOnly, notedRows } from './noted.ts';

const empty = { notes: '', email: '', configuration: '', budget_lakhs: null, preferred_location: '', timeline: '', profile: {} };

test('only what a person noted is shown, with the budget as elsewhere', () => {
  assert.deepEqual(notedRows({ ...empty, notes: 'Wants sea view', budget_lakhs: 150, profile: { funding: 'Loan', address: ' ', unknown: 'x' } }), [
    { label: 'Notes', value: 'Wants sea view' }, { label: 'Budget', value: '₹1.5 Cr' }, { label: 'Funding', value: 'Loan' },
  ]);
  assert.deepEqual(notedRows({ ...empty, profile: '{"occupation":"Doctor"}' }), [{ label: 'Occupation', value: 'Doctor' }]);
});

test('nothing noted, or an older server, shows nothing', () => {
  for (const d of [undefined, null, empty, { ...empty, profile: '' }, { ...empty, profile: 'broken' }, { ...empty, profile: null }]) assert.deepEqual(notedRows(d), []);
});

test('correcting the name sends the name and nothing else', () => {
  const before = { name: 'Rahull', email: '', project_id: 1, configuration: '', budget_lakhs: null as number | null, preferred_location: '', timeline: '' };
  assert.deepEqual(changedOnly({ ...before, name: 'Rahul' }, before), { name: 'Rahul' });
  assert.deepEqual(changedOnly({ ...before }, before), {});
  assert.deepEqual(changedOnly({ ...before, budget_lakhs: null }, { ...before, budget_lakhs: 90 }), { budget_lakhs: null });
});
