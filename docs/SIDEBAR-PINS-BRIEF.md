# Owner's brief: sidebar pinning (agreed 29 Nov 2026)

Goal: each person keeps the parts of the CRM they use every day at the top of the menu, one tap away, on desktop and phone.

1. **Pin and unpin.**
   - Desktop: hovering a menu item shows a pin icon; click to pin or unpin.
   - Phone: press and hold an item for a small sheet with Pin to top or Unpin.
   - Right-click on desktop shows the same options.
   - A toast confirms each action ("Leads pinned") with Undo.
2. **Pinned section** at the very top of the sidebar, above Daily work, titled "Pinned".
   - Items still appear in their normal group too.
   - Live count badges (overdue follow-ups, unread WhatsApp and so on) also show on pinned items.
   - At most 8 pins; a ninth explains the limit.
   - Collapsed sidebar: pinned icons first, then a thin divider.
   - With no pins the section is hidden, and a one-time tip says "Tip: pin the pages you use most."
3. **Order.**
   - Drag pinned items to reorder them.
   - Keyboard and phone: Move up and Move down in the item's menu.
4. **Phone tab bar.**
   - The bottom tab bar uses the first four pins, plus More.
   - With no pins it keeps today's default tabs.
5. **Saved per person on the server**, so pins follow a person to every device.
   - Store them as a user preference: an additive column or a settings row per user. No destructive changes.
   - Endpoints: GET and PUT `/api/account/pins`, for the signed-in user only. The server validates every path against the list of allowed menu paths.
   - A pin whose page the person can't open (a permission or a feature switch) is hidden until it is allowed again. It is not deleted.
6. **Starting pins by role** for people who have never set pins:
   - telecaller: Calling, Leads, Follow-ups
   - sales roles: Leads, Follow-ups, Site visits
   - admin and managers: Dashboard, Leads, Approvals

   Only paths the person can open are used. The admin gets "Reset everyone's pins to the default" in Settings → Features, with a confirmation and an audit entry.
7. **Look.**
   - A small slide-in when an item is pinned, with no slide under reduced motion.
   - All themes and dark mode.
   - Touch targets of at least 40px.
   - Plain English.
