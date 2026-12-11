# Lead warning tags

Small coloured tags on a lead that tell the team "look before you call". They show on the **Leads** list (table and
phone view) beside the labels, and in the header of each **lead page**. Nothing new is saved for them: they are worked
out each time from the history the CRM already keeps (enquiries, calls, phone calls and comments). **No database
changes** were made.

## The tags

| Tag | Colour | What it means |
| --- | --- | --- |
| **Enquired 3×** | Amber | The same customer enquired more than once (for example from a Meta ad and then the website). The number is the total number of enquiries. |
| **Possible duplicate** | Violet | Another lead matches by the rule on the **Duplicates** page (below): the same email, the same or a similar full name, or the same number history. Merged and deleted leads are left out, only leads you are allowed to see are counted, and pairs marked **Not duplicates** are left out. Tap it to see the matching leads and a link to the **Duplicates** page. |
| **Called by 3 people** | Red or grey | Two or more staff called this lead in the last **7 days** (app calls, company-phone calls and logged calls all count). Red when someone other than the lead's owner or pre-sales person called; grey when only they did. |
| **3 people working this lead** | Red or grey | Same as above, but at least one person only wrote a comment (a typed note, or a call result with words in it) without calling. Automatic entries such as "Labels updated" or "Called despite warning" are not comments. |

Tap a "Called by" / "people working" tag on the lead page to see each person, whether they called or commented, and
when ("Priya (owner) · Called · 12 min ago").

## Working on it now

- A lead page tells the server every 20 seconds that you have it open, or that you are on a call with it. This is
  kept in the server's memory only (never saved, never logged) and drops after 45 seconds without news.
- Others then see a banner on the lead page: **"Rahul is on a call with this lead now"** (red) or **"Priya has this
  lead open"** (amber), and a pulsing dot with the name on that row of the Leads list.
- Above the comment box: **"Rahul is also here. Check new comments before writing."** New comments from others
  appear on their own.
- A call started from the app whose result is not saved yet also counts as "on a call" (for up to 15 minutes).

## Before calling

When you press **Call** (lead page, follow-ups, calling session) the app checks first and asks **"Call anyway?"** if:

- someone else called this lead in the last **30 minutes** ("Priya (owner) called this lead 12 min ago."), or
- someone else is on a call with it right now, or
- the lead belongs to someone else and you are not its owner or pre-sales person ("This lead belongs to Priya.").

It only warns; it never blocks. **Call anyway** goes ahead and, once the call has really started, adds a note to the
lead, "Called despite warning", naming who had called before, so managers can see it. If the call cannot start, no
note is left. This note does not count as a comment and does not make the lead look recently worked. Owners are never warned about their own calls. In a calling
session (calling lists already give each number to one person) the warning shows only if someone else called in the
last 30 minutes or is on a call now.

## Filters and the manager count

- On the Leads page, three quick filters: **Enquired again**, **Possible duplicates**, **Several callers**
  (two or more people worked the lead this week). The page count, stage tabs and downloads all follow them.
- Managers (anyone who can reassign leads) see a chip such as **"12 leads called by several people this week"**;
  tapping it applies the Several callers filter.
- The old **Find duplicates** window is now the **Duplicates** page (below). Old links to it open the page.

## Who wrote which comment

In a lead's activity history every comment shows who wrote it. When two or more different people commented in the
last 7 days, each comment also gets a small coloured **"by Rahul"** tag, one steady colour per person.

## Duplicates page

Open it from the **Duplicates (N)** button at the top of the Leads page (N is the number of groups), from **More →
Duplicates**, or from a lead's **Possible duplicate** tag (that lead's groups come first). The address is
`/leads/duplicates`, and every filter is kept in the address, so a link opens the same view.

**One rule.** The tag, the **Possible duplicates** quick filter on the Leads page and this page all use the same
matching rule, so a lead with the tag is always in a group here, and the other way round. Two leads match when they
have:

| Reason | What matches |
| --- | --- |
| **Same email** | The same email, ignoring capitals and spaces at the ends. |
| **Same full name** | The same name with dots and extra spaces ignored, and only names of two words or more ("Rahul Sharma", never a lone "Rahul"). |
| **Similar name** | The same name once titles (Mr, Mrs, Ms, Miss, Dr, Shri, Smt) are left out and "Md", "Mohd", "Mohammad" and "Mohammed" count as one. Still two words or more. A group that is exactly one full name shows only as Same full name. |
| **Same number history** | The same last 10 digits of a phone number, counting the numbers of leads that were merged into a lead before. For example, a merged number that came back as a new lead typed another way ("09820012345" and "+91 98200 12345"). |

**Filters:** the reason chips above (plus **Enquired again**: a lead in the group enquired more than once, and
**Called by several people**: two or more people worked a lead in the group in the last 7 days), Project, Owner (the
team members you can see), Source, Added (last 7 or 30 days), Stage, and a search by name, email or the last 4 digits
of a phone number. A group shows when at least one of its leads matches the filters. Sort by newest group, biggest
group or most callers. 20 groups per page.

**What each group shows:** why the leads match, how many there are, and the leads side by side: name, phone, email,
project, owner, stage, when added, when last worked, how many times the customer enquired and how many people worked
it this week. The summary on top reads "N groups · M leads · K called by several people".

**Who can do what.** Everyone sees the groups among the leads they are allowed to see; a lead outside your view is
never shown, so a group needs two leads you can see. Phone numbers are hidden for roles that hide them (and their
email too), and those roles can search a number only by its last 4 digits. People who can delete leads also get:

- **Keep this one**: merges the other leads of the group into the one you keep. Calls, notes, follow-ups, site visits,
  WhatsApp messages and labels move across; WhatsApp consent stays with each number. A group of three or more is
  merged one lead at a time. This cannot be undone.
- **Not duplicates**: hides the group for everyone (and the tag on those leads). It comes back only if a new matching
  lead arrives. The answer is kept as pairs of lead ids in the existing settings store (key `duplicate_dismissed`, the
  newest 5,000 pairs), and each one is written to the audit log.

As with the tags, **no database changes** were made: no new tables, columns or indexes. The page is worked out from
the leads each time; the count on the Leads page button may be up to a minute old.
