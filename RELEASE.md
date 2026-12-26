# EXWA 0.3.36 — Lifeline

Update the package already installed on your phone. Use exwa-0.3.36.apk for app.orubus.exwa and exwa2-0.3.36.apk for app.orubus.whatsapp. Keep EXWA installed and allow extra time and free space for the first start of each account.

- SQLite 3.55.0 and separate notification reads reduce exposure to database locking problems.
- First start checks a copy of the prior database, including pending transactions. If damaged, EXWA tries to rebuild readable records with fresh indexes. It retains the originals in private storage. Unreadable data may be lost.
- Each running account checks every 30 minutes for a verified snapshot due every six hours. The two newest successful snapshots stay in private app storage. They do not include external media and cannot survive uninstalling or clearing app data. Background contact lookups may lag behind recent changes.
- Preserve WebRTC JNI initialization classes in signed builds.

If migration cannot safely finish, keep the installation intact for recovery.
