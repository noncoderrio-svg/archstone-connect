# Shared leads: one customer, many callers, one admin view

Status: approved 26 Dec 2026, being built. The decisions below are final.

## The idea in one line

A new lead can go to several callers at once. Each caller works it privately with their own project. The admin sees one lead with everything every person did.

## Improved prompt

> Build "Shared leads" in Archstone Connect (web and Android app).
>
> 1. **Sending a lead.** When a lead arrives, or when the admin picks a lead, it can go to one person (as today), to all callers on duty, or to people the admin selects. Rules can do this by source or campaign.
> 2. **Own project.** Each caller has their own project on that lead. Script, cost sheet and site visit use that project.
> 3. **Own work only.** A caller sees only their own stage, heat, tags, notes, follow-ups, site visits, call history and recordings on a shared lead. The server enforces this for the web, the app, search, exports and AI answers. It is not just hidden on screen.
> 4. **Admin page.** The admin opens one lead and sees one card per caller: project, stage, calls, talk time, last call, recordings, visits, next follow-up. Tapping a card shows only that person's work. "Everyone" shows one combined timeline with names and recordings.
> 5. **Customer safety.** Name, phone, and WhatsApp consent are shared by all. "Do not contact" from a caller closes only their part; the admin can stop everyone. There is a gap between calls from different callers and a daily limit.
> 6. **Old leads keep working exactly as today.** Shared leads are a switch, off at first.

## What matches today

| Boss's need | Today | Notes |
|---|---|---|
| Lead goes to all or selected people | Missing | Rules can list many people, but they take turns. Each lead goes to one. |
| Own project per caller | Missing | A lead has one project. Only site visits keep their own. |
| Own activity only | Missing on the lead page | Anyone who can open a lead sees everyone's work on it. |
| Own stage, heat, tags, notes | Missing | One shared value each. The last person to save wins. |
| Calls and recordings under the right person | Ready | Five people calling one customer gives five calls on one lead, each under the right name. |
| Admin sees one lead with all work | Partly | The data is there but mixed, with no per-person view. |

## Design choice

Keep **one lead** and add a "people on this lead" record, one row for each person, holding their project, stage, heat, tags, notes, last result and next step.

Not chosen:
- **A copy of the lead per caller.** The CRM allows one lead per phone number. Copies would confuse call-backs and WhatsApp replies and inflate lead counts and cost per lead.
- **One owner plus viewers.** Quick, but everyone would see everyone's work and share one project.

## Steps

1. **Admin "People on this lead" page.** Read-only, uses data already stored, no change for staff.
2. **Sharing and privacy together, in one release.** Wider access must never go live before the privacy filter.
3. **Send to all or selected automatically**, plus each person's calling queue and response alerts.
4. **Android app:** people cards for the admin and multi-select assign.
5. **Targets and reports** that credit the right person.

## Decisions for the boss

| # | Question | Decision |
|---|---|---|
| 1 | Who is "all", and how many may call one customer? | People on duty, at most 5. New leads only. |
| 2 | One caller marks Lost, Booked or Do not contact. What happens to the others? | Lost closes only their part. Booked stops the others and tells the admin. Do not contact closes only that caller's part and tells the admin, who can stop everyone. |
| 3 | Who gets credit? | Visit: the person who booked it. Booking: the person who asked for it and was approved. |
| 4 | Who sees everyone's work? | Admin sees all. Managers see their own work and their team's. |
| 5 | May callers know others are calling? | No, never. The gap between callers and the daily limit work silently, and only the admin sees them. |
| 6 | Who answers WhatsApp, and who may hear recordings? | One named person owns the chat. Callers may play only their own recordings. |

## Problems to fix along the way

- Booking or completing a site visit can move an already Booked lead back to a visit stage.
- "Wrong Number" or "Do not contact" from one person stops everyone today. On shared leads it must close only that person's part.
- Any person working a lead can remove Do not contact.
- A new follow-up or site visit goes to the lead's owner, not to the person who created it.
- Closing Managers count as managers in the code, so a simple "managers see all" rule would hide nothing from sales staff.

## Checks before release

- A caller signed in on web and app, and through AI and exports, never receives a colleague's work on a shared lead.
- Leads with one owner behave exactly as before, and existing tests pass.
- Two callers can hold different stages, tags and projects without overwriting each other.
- Merge, erase and Meta feedback handle people on a shared lead.

This comes from reading the code. Live settings were not checked.
