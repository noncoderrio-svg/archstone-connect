# Owner's brief: admin delete controls for the call system (agreed 29 Nov 2026)

Goal: an admin can delete anything in the call system, safely: nothing disappears by accident, everything can be restored for 30 days, and every delete is logged.

## What can be deleted
| Item | Where | Effect |
| --- | --- | --- |
| Call recording (filed or parked) | Calls → Recordings, lead call history, player | Audio removed; the call entry stays, marked "Recording deleted by <name>". |
| Call entry (`phone_calls` row) | Calls → Calls, Review queue, lead call history | Hidden from every list, count, dashboard and report, together with its recording(s) and AI results. |
| Phone (`call_devices`) | Calls → Phones | Signed out (token revoked) and removed from the list. Calls and recordings stay, unless the admin ticks "Also delete this phone's calls and recordings". |
| AI summary / transcript | Player, lead call history | Only the AI results and pending suggestions are removed; the recording stays. |
| Uploaded app file (APK) | Calls → Phones | Download stops until a new file is uploaded. |
| Unmatched / ambiguous calls | Review queue | One at a time, or "Delete all older than 30 days". |

## Bulk delete
- Row checkboxes in Calls and Recordings lists with a sticky ActionBar ("3 selected · Delete").
- Filtered delete ("all recordings of this employee before 1 Nov"): server returns the exact count and size first.

## Safety
- Confirm every delete with what will go ("12 recordings, 340 MB"). Bulk delete of more than 20 items also requires typing DELETE.
- 30-day Trash: deletes are soft (deleted_at, deleted_by). A Trash tab lists them with Restore. After 30 days the scheduler removes them for good (files securely removed). The admin can empty the trash early, permanent, confirmed again.
- Everything is audited. The audit log itself can never be deleted.
- Permission: new `calls.delete`, admin only by default, grantable on the Access tab. Existing `recording.manage` delete of a single recording keeps working but now goes to Trash.
- Never touches the employee's phone. Never deletes leads (existing lead erase unchanged).
- Deleted items must never leak: excluded from all lists, counts, play/download endpoints (404), AI, dashboards, exports.

## Look and feel
- Red Delete inside each row's ⋯ menu and in the player, not a big easy-to-hit button.
- Toast with Undo for 10 seconds after a delete (Undo = restore).
- Storage numbers update immediately ("Freed 340 MB").
