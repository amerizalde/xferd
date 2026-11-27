# Publishing to F-Droid — checklist

## Phase A — repo & code readiness (before any MR)

- [ ] Finalize name + application id (package id is permanent on F-Droid —
      pick deliberately; `xferd` is a placeholder). Suggested id shape:
      `dev.<yourdomain>.xferd` (domain ownership not required by F-Droid,
      consistency is).
- [ ] `gradle/wrapper` committed, build works from a clean clone
      (`./gradlew assembleRelease`) — F-Droid builds from source with the
      commit tag.
- [ ] Release signing: generate an F-Droid-style signing key, keep the
      keystore OUT of the repo (`.gitignore` covers `*.keystore`/`*.jks`).
- [ ] `targetSdk` ≥ F-Droid's current minimum (35 as of late 2026).
- [ ] No nonFree deps/assets (check `gradle dependencies`; NanoHTTPD +
      ZXing core are fine).
- [ ] ProGuard/R8 enabled for release; verify the app runs with R8 on
      (NanoHTTPD keep rules).
- [ ] In-app explanation screen before the MANAGE_EXTERNAL_STORAGE prompt
      (F-Droid review requirement for All Files Access) + QUERY_ALL_PACKAGES
      explanation in the app description.
- [ ] `versionCode`/`versionName` from git tags (F-Droid updates by tag).

## Phase B — metadata (scaffolded under fastlane/)

- [ ] `fastlane/metadata/android/en-US/title.txt` ≤ 50 chars,
      `shortdescription.txt` ≤ 80, `full_description.txt` — include the
      permission explanations (All Files Access, QUERY_ALL_PACKAGES,
      INTERNET-for-donation-stats opt-in).
- [ ] Icons: `app/src/main/ic_launcher` (adaptive), `fastlane/metadata/android/en-US/images/icon.png` (512×512), `featureGraphic.png` (1024×500), 2–8 screenshots (1080p). All original artwork.
- [ ] Privacy-policy URL (GitHub Pages page — see SPEC.md §6) in the
      full description.

## Phase C — submission

- [ ] Host the code (Codeberg/GitHub). Tag `v1.0.0` (signed commits/ tags
      preferred).
- [ ] Reproducible builds: F-Droid will build twice and diff. Mitigate the
      usual drift: fixed `versionCode`, no `System.currentTimeMillis()`/
      `BuildConfig` timestamps in code paths, fixed Kotlin/AGP toolchain
      (F-Droid builds with its own container — match their Gradle version
      in the wrapper).
- [ ] Open MR against `fdroiddata`: `metadata/<id>.yml` with
      `Categories: [File Transfer, Media & Video]`, `License: Apache-2.0`,
      `WebSite`, `SourceCode`, `MaintainerEmail`, `IssueTracker`,
      `AllowedAppCategories`… and `Builds:` stanza (`gradle:` version,
      `source:` tag, `target:`).
- [ ] Build status + `fdroid build server: v1.0.0` green, review
      responsiveness (expect 1–3 weeks first inclusion).

## Phase D — post-inclusion

- [ ] Add repo badge to README; tag every release; F-Droid auto-builds tags
      every ~12 h.
- [ ] (Optional, later) Google Play SAF-flavor variant — separate
      application id is NOT allowed; same id, flavor-split by build type,
      Play metadata separately.
