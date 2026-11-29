# Owner's brief: notification sounds (29 Nov 2026)

"Add a notification sound system: a default, or changed by the admin panel, by upload."

## Goal
Every alert in the CRM plays a clear, pleasant sound, so staff never miss a new lead or a customer message. The admin sets the company default and can upload the company's own sounds. Each person can adjust it for themselves within what the admin allows.

## Sound for each kind of alert
| Alert | Default sound |
| --- | --- |
| New lead assigned to me | "New lead" chime (bright, 2 notes) |
| Customer WhatsApp message | "Message" pop |
| Follow-up due now or overdue | "Reminder" bell |
| Site visit starting soon or the customer arrived | "Visit" tone |
| Approval waiting (managers) | "Approval" knock |
| Booking made or payment received | "Success" celebration |
| Anything else | Soft default ping |

- The CRM ships 6 to 8 built-in, royalty-free sounds made for it, short (under 2 seconds) and not harsh.
- No sound files are copied from other apps.

## Admin panel (Settings → Notifications → Sounds)
- **Per alert type:** choose a built-in sound, an uploaded sound, or **No sound**, each with a ▶ Play button to hear it.
- **Upload your own sound:**
  - MP3, WAV, OGG or M4A, at most 1 MB and 5 seconds.
  - The server checks the file really is audio, keeps it privately and serves it only to signed-in staff.
  - Each upload has a name, Play, Use for… and Delete. A deleted sound falls back to the default.
- **Company volume:** default 70%.
- **Quiet hours:** for example 9 pm to 8 am with no sounds, using the existing quiet-hours setting where one exists.
- **Lock:** a "Staff may change their own sounds" switch, on by default.
- Every change is written to the activity log.

## Each person (Account → Notifications)
- Sound on or off, volume, and their own choice per alert type, when the admin allows it.
- "Use company default" resets their choices.
- A test button plays every sound once.

## Behaviour
- **When sounds play:** for new alerts that arrive live, not for old ones loading on page open.
- **Bursts:** at most one sound every 2 seconds (no machine-gun effect when 10 leads arrive at once). The most important type wins.
- **Browser autoplay rules:** sound starts after the person's first tap or click on the page. If sound is blocked, a small "Tap to turn on sounds" hint appears once.
- **Phones:**
  - The installed CRM app and the browser use the same sounds while the app is open.
  - Phone push notifications use the phone's own notification sound. Custom push sounds need the native app update, which is a later step.
- **No extra load:** sounds are preloaded once and cached.
- **Accessibility:** sound never replaces the visual alert. The bell badge and toast still show.

## Rules
- No new npm dependencies.
- Uploads are validated (type, size, length), with no public links.
- Plain English.
- Works in all themes, in dark mode and on phones.
- Nothing about existing notifications is removed.
