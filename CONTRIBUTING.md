# Contributing to exwa

Thanks for helping build exwa. Short rules keep the codebase shippable.

## Ground rules

1. **Components stay decoupled.** `ui/components/` pieces must not import
   screens or each other; screens compose them. The UI layer never imports
   the WhatsApp protocol; the Rust core never imports Android UI. If a
   change adds a cross-dependency, it is a design change — discuss it in an
   issue first.
2. **Honest copy.** Errors and statuses are short, literal and never
   decorative ("Reaching WhatsApp", not "Something went wrong, please try
   again later").
3. **No new endpoints.** The engine talks to `web.whatsapp.com` and to the
   loopback API. Nothing else. PRs adding telemetry are rejected.
4. **Rust changes need tests.** `core/` has 22 unit tests including a
   byte-parity fixture against the reference encoder; keep them green and
   add coverage for wire-format work.
5. **Kotlin changes compile against the real toolchain.** Run
   `gradlew :app:compileReleaseKotlin` locally; CI runs the full build.

## Local build

See the README's "Build from source" section (JDK 17, Android SDK 35,
cargo-ndk for the core).

## Pull requests

- One concern per PR. Keep commits titled `area: what changed`.
- Screenshots/GIFs for UI changes.
- State the user-visible behavior change in the PR body.

## Release process (maintainers)

Tag `vX.Y.Z` on `main` → GitHub Actions builds and signs the APK → the
release pins sha256 in `site/ota/latest.json` → site redeploy → in-app OTA
picks it up.
