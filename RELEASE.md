# 0.2.3 — Tideglass (major)

**The session behaves like the tide — it goes out, it always comes back.
Tideglass is the release where nothing can silently log you out, the sync
runs the moment login is confirmed, and the glass is finally visible.**

Three separate failure paths were all converging on one symptom — "the app
logged me out and my chats are gone": a startup reconciliation that flipped
`linked` off after one cold engine read, a 409/440 conflict handler that
destroyed credentials WhatsApp still considered valid, and a session-store
recovery that moved the whole SQLite store aside on a transient lock. All
three are gone. Offline is now the easy case: with zero network the app is
exactly as you left it — linked, chats loaded, fully usable.

### Fixed
- **Going offline no longer logs you out.** The engine's startup
  reconciliation compared prefs against `pair.status` seconds after boot and
  one failed read wiped the session flag. That auto-unlink path is deleted;
  the ONLY event that can return the app to the login screen is the edge's
  own verdict (`pair.failed` / reason=unlinked) — WhatsApp actually
  rejecting the device. A lost connection is a lost connection, not a
  logout.
- **The conflict race that ate sessions.** A `stream failure` with 409/440
  (device slot taken over — a stale relay socket signing off late, or two
  engine instances racing) used to reset `registered=false` and destroy the
  credentials while WhatsApp still had the device registered. Conflicts now
  reconnect like Baileys and whatsmeow do; only a real unregistration
  (401/403 with an explicit logged-out verdict) resets. The relay's pairing
  socket also signs off within 400ms of the link landing, so the app's
  first connect never collides with it.
- **The session store survives a process kill.** `Store::open` moved the
  whole store aside on the FIRST open failure — a transient WAL lock right
  after a kill erased the credentials. Three spaced retries now run before
  any recovery.
- **Real profile, no placeholders.** The You page shows the account's
  actual WhatsApp display name and avatar — fetched from the live session
  (`w:profile:0`), cached in the store, shown offline too. The
  "++234…" double-plus number bug is fixed for good.
- **Liquid glass you can see.** The drawn-frost tier was a near-invisible
  0.05 wash — panels read as "just a border". Every tier now renders a real
  translucent slab: depth shadow, strong frost, bright bevel, specular wash
  (orubus-graphics-ui v0.3.0). A GPU hiccup degrades ONE panel to frost
  instead of silently flattening everything; the blur radius has a floor.
- **Light mode is global.** Screens hardcoded the dark replica ink no matter
  the theme — light mode only ever reached the system bars. Every surface
  (chats, chat, you, bubbles, chips, menus, composer) now resolves through
  one theme palette with proper text contrast in both inks.
- **The send button follows your accent.** The chat composer carried a
  hard-coded WhatsApp green; your accent is the accent.

### New
- **Log out, properly.** A real Log out row in Settings with a confirmation:
  wipes the local session, generates a fresh identity for the next link,
  returns you to the login screen. `session.logout` in the core.
- **Icon-only tabs.** The labels under the bottom tabs are gone; the pill
  shrinks and breathes, the liquid blob still glides on spring physics.
- **The black bottom bar is gone.** Edge-to-edge with no enforced navigation
  contrast — the app draws behind the gesture strip in both themes.
- **This site wears the real mark.** The monochrome shark-bubble icon on
  every favicon, touch icon and header — same as the repo.
