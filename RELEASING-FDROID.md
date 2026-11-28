# Publishing to F-Droid — checklist

## Phase A — repo & code readiness (before any MR)

- [x] Name: **xferd**, application id: **`dev.xferd.server`** (permanent on
      F-Droid — chosen deliberately; `dev.xferd.server` ships in the code).
- [x] `gradle/wrapper` committed (gradle 8.11.1), build works
      (`./gradlew assembleRelease`).
- [x] Release signing: keystore at `~/.hermes/secrets/xferd-release.keystore`
      (alias `xferd`, ~30y validity, passwords in sidecar file, both chmod 600,
      OUTSIDE the repo; `local.properties` carries the paths, gitignored).
      Note: PKCS12 — keyPassword must equal storePassword (JDK ignores
      -keypass for PKCS12). Cert SHA-256 31000aa82b3560fc07181a033b917575.
- [x] `targetSdk` 35 (≥ F-Droid minimum).
- [x] No nonFree deps (NanoHTTPD + ZXing core).
- [x] ProGuard/R8 enabled for release (301 KB APK); R8-on device run:
      verified green on tablet (signed v1.0.0): version/images 921/videos 2/
      files 141, thumb (probe-URIs fix), fs stream + Range 206, zip entries,
      clipboard round-trip, packages 518.
- [x] In-app explanation screen before the MANAGE_EXTERNAL_STORAGE prompt
      (`showStorageExplain` in MainActivity, F-Droid requirement) + QUERY_ALL_PACKAGES
      explanation in the app description (full_description.txt).
- [ ] `versionCode`/`versionName` from git tags (F-Droid updates by tag).

## Phase B — metadata (scaffolded under fastlane/)

- [ ] `fastlane/metadata/android/en-US/title.txt` ≤ 50 chars,
      `shortdescription.txt` ≤ 80, `full_description.txt` — include the
      permission explanations (All Files Access, QUERY_ALL_PACKAGES,
      INTERNET-for-donation-stats opt-in).
- [x] Icons: `fastlane/metadata/android/en-US/images/icon.png` (512×512,
      original PIL artwork), `featureGraphic.png` (1024×500, original).
      Adaptive `ic_launcher` in res.
- [x] Privacy-policy page: `docs/privacy.md` → GitHub Pages at
      https://amerizalde.github.io/xferd/privacy.html (URL in full
      description).
- [x] Screenshots: 4 web-UI phone shots (1080x1200: Images, Files, Videos,
      Apps) + tablet shot (2560x1600 running state with donation QR).

## Phase C — submission

- [x] Hosted: https://github.com/amerizalde/xferd — tag `v1.0.0`.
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
