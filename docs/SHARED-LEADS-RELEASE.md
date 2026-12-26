# Shared leads: release and rollback notes

The feature is off until an admin turns it on in Settings, Features.

## Before the release
- Make a database backup, and another just before sharing is first turned on.

## If something goes wrong
- **Before any lead has been shared:** the older version (commit `ae82cc6`) can be put back safely.
- **After the first lead has been shared:** do not go back to `ae82cc6`. It does not know about shared leads, so the main person would
  read every colleague's work and the other callers would lose the lead. Turn sharing off in Settings, Features (privacy still holds) and
  fix the problem in the new version.
- **If the older version must run anyway:**
  1. Stop the server. Save the ids from `SELECT DISTINCT lead_id FROM lead_members WHERE do_not_contact = 1`.
  2. Run `UPDATE leads SET do_not_contact = 1 WHERE id IN (SELECT lead_id FROM lead_members WHERE do_not_contact = 1);`
     Otherwise customers who said "do not contact" can be called again.
  3. Do not erase customers while it runs. If one was erased, restore and erase that lead again on the new version.
  4. When the new version is back, review the saved leads: they are now blocked for everyone.
