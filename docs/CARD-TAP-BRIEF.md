# Owner's brief: tap anywhere on a card to open it (agreed 29 Nov 2026)

Any card, tile or list row that represents one thing opens that thing when tapped anywhere on it, not only on its name.

## What opens what
| Card or row | Opens |
| --- | --- |
| Lead (list, board, search, dashboard queues) | Lead page |
| Follow-up | Lead page at that follow-up |
| Site visit | Visit details |
| Booking | Booking details |
| Payment | Its booking at the payment |
| Project | Project page |
| Unit | Unit details |
| Property file | In-app viewer for PDF and images; other types download |
| KYC document | Viewer, only for people allowed, view still logged |
| Call | Call details on the lead |
| Recording | Player starts that recording |
| Partner | Partner page |
| Approval | Approval details |
| Team member | Their performance page |
| Dashboard tile | Its filtered list (already) |
| Notification | What it is about |

## Inner controls keep their own action
Call, WhatsApp, Done, ⋯ menu, checkboxes, play and download do only their own job. Use event checks so a click inside an interactive child, or a text selection drag, never opens the card.

## Feel
- Hand cursor, gentle lift, brand-tinted border and a small arrow on hover.
- A press state on tap.
- Keyboard: Tab to the card, Enter opens it, visible focus ring.
- Screen readers: the card is a link with a clear label, for example "Open lead Rahul Mehta".
- Ctrl-click, Cmd-click and middle-click open a new tab where the target is a URL.

## File viewer
Full-screen viewer for PDFs (the browser's built-in PDF view in an iframe or object) and images:
- zoom, next and previous within the list
- Share on WhatsApp for people who already have that permission, using the existing send-file flow
- Download, and a loading state
- a large close button on phones

Other types download.

## Rules
- Only what the person may already open; others stay plain.
- Existing audit logging for documents and recordings stays.
- No new npm dependencies.
- Plain English.
- Themes, dark mode and phones keep working.
- Animate only transform and opacity.
