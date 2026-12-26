# EXWA 0.3.39 — Continuity

Install the APK for the EXWA package already on your phone. Keep the existing installation and linked session.

- Reuse the read-only history connection and retry temporary database lock failures.
- Commit live messages and inbox changes together. Preserve newer previews on delayed delivery.
- Import recent text from a direct WhatsApp chat using the local import action in settings or by sharing a text export to EXWA. Confirm the account, your name in the export and the destination before importing.
- Label imported copies and skip matching messages on retry. Matching uses direction, minute and text because exports do not contain original message IDs.

Imports cover the last 30 days of supported text. They do not restore attachments, group messages, server-side records or delivery receipts. Use the original phone’s date order and time zone. Keep the original WhatsApp history.
