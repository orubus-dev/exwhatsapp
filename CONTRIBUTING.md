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

## Release naming (0.2.0+)

- **Major releases** (`x.y.0`, feature drops) carry a **name**: 0.2.0 is
  "Astral", 0.2.1... no — patches never get names. Pick one word,
  lowercase in running text (Astral), quoted in the changelog heading.
- **Patch releases** (`x.y.z` with z > 0) are plain numbers, no name.
- Every release — named or not — ships release notes that explain the
  fixes and the new features in plain language.

## Versioning

exwa versions are `MAJOR.MINOR.FEATURE[.PATCH]` — e.g. `0.1.7` or `0.1.6.1`.

- **Feature releases** bump the third number: `0.1.6 → 0.1.7`. Anything that
  adds or changes user-visible behavior — new features, new screens, new
  engine capabilities — goes here.
- **Patch / delta releases** add a fourth number: `0.1.6.1`. They carry
  **bug fixes only** — no new features, no UI redesigns, no protocol
  changes. If another bug shows up on the same build, bump again:
  `0.1.6.1 → 0.1.6.2 → 0.1.6.3 …`. A user should be able to tell from the
  version alone whether an update changes what the app can do.
- `versionCode` is a plain monotonic integer — every release increments it
  by one regardless of kind (OTA and installer both rely on it).
- The tag is always `v` + full versionName, so a patch release tags as
  `v0.1.6.1` and the CI release + OTA manifest pick it up unchanged.

## Release process (maintainers)

Tag `vX.Y.Z` (or `vX.Y.Z.N` for a patch) on `main` → GitHub Actions builds
and signs the APK → the release pins sha256 in `site/ota/latest.json` →
site redeploy → in-app OTA picks it up.

## Contact

- **Bugs and feature ideas**: open a GitHub issue (the bug template keeps
  reports useful).
- **Direct line to the maintainer**: **orubusdev@gmail.com** — use it for
  anything that does not fit an issue: early ideas, coordination,
  questions about the protocol work, or a heads-up before a big refactor.
- Security matters go to the same address — see SECURITY.md for what to
  include.
