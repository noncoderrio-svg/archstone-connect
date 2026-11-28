# Owner's brief: on/off switches for every module (29 Nov 2026)

"Payment follow-up, Redevelopment, Discount approvals, keep an on/off switch, and KYC documents as well. For all features on this CRM, an on/off switch controlled by the admin."

## Goal
Settings → Features becomes the single place where an admin switches whole parts of the CRM on or off for the whole company. Switching off hides the part everywhere and blocks it on the server. Switching on brings it back exactly as before. **No data is ever deleted by a switch.**

## Switches
Every new switch defaults to **On**, so deploying changes nothing for anyone until the admin turns something off.

Owner's named switches:
- **Payment follow-up**: `/payments` page, menu item, payment tiles and links on the dashboard, payment sections on bookings and leads, payment reminders in the scheduler.
- **Redevelopment**: `/redevelopment` page, menu item, its endpoints.
- **Discount approvals**: discount requests on the lead and cost sheet, discount approvals in Approvals, the discount limit in Settings, Rules. When off, no new discount can be requested; existing approved discounts stay on their bookings unchanged.
- **KYC documents**: the "KYC and documents" card on the lead page (upload and view PAN, Aadhaar and other files) and its endpoints. Keep the existing "KYC number checks" switch separate, labelled clearly.

Every other optional module:
- Calling (dialer)
- Calls and Recordings
- Site visits
- Calendar
- Projects and Units
- Property files
- Approvals
- Bookings
- Channel partners
- Broadcasts (campaigns)
- Lead routing
- Performance
- Reports
- Monitor
- AI assistant (the floating assistant and AI buttons)
- AI marketing team (exists)
- Bulletin bar (exists)
- Duty and shifts (exists)
- Mobile app download (exists)

Always on, with no switch: Dashboard, Leads, Lead page, Follow-ups, WhatsApp Inbox, Team, Settings, Account. These are the core of the CRM and Settings must stay reachable.

## Behaviour when a switch is off
- **Menu, phone tab bar and command palette:** the item is hidden.
- **Dashboard:** tiles, charts and links that lead to that module are hidden. No dead links.
- **Visiting the URL directly** shows a friendly page: "This part of the CRM is switched off. An admin can switch it on in Settings, Features." Admins get a button that goes there.
- **Server:** that module's endpoints answer 404 "This feature is switched off by the administrator." Webhooks that receive outside data (for example lead sources) must keep accepting data, so nothing is lost.
- **Background jobs** for that module stop, such as payment reminders. Data stays.
- **Permissions:** a switch is a company-wide master switch on top of permissions. A person still needs their permission when the module is on.
- **Dependencies:** switching off Bookings also hides Payment follow-up, because payments belong to bookings. The Features screen says so and shows Payment follow-up as unavailable while Bookings is off.

## Features screen
- Grouped: **Sales**, **Money**, **Growth**, **Calls and AI**, **Team and admin options**.
- Each row has a name, a one-line plain-English description and an on/off switch.
- One **Save** button. Before saving, a summary appears, for example "You are switching off: Redevelopment, Discount approvals". Data is kept.
- Only admins can change switches. Every change is audited, listing which switches changed.

## Must not break
- Every existing test keeps passing.
- `PUT /features` keeps accepting partial bodies.
- Existing saved switch values keep their meaning.
- Nothing is deleted.
- With all switches on, the CRM behaves exactly as today.
