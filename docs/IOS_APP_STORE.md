# iOS App Store release checklist

Status: the iOS app exists in this repository (`ios/`, Swift screens mapped to the shared editor in
`tools/parity_ios.json`), but there is no App Store release yet. This is an account/distribution task,
not a code task — nothing below can be completed from the repository alone.

## What is needed from the maintainer

1. **Apple Developer Program** membership for the publishing account (individual or organization;
   an organization account needs a D-U-N-S number). This is the recurring fee and the identity Apple
   will display as the seller.
2. **A signing setup**: Xcode on a Mac (the iOS target cannot be built on Linux/Windows CI),
   an Apple Distribution certificate and an App Store provisioning profile for the app's bundle id.
3. **App Store Connect listing**: name, subtitle, description, keywords, support/marketing URLs,
   category, age rating questionnaire, and screenshots (iPhone and iPad sizes exist in the editor's
   layout system; capture them from the iOS build).
4. **Privacy manifest** (`PrivacyInfo.xcprivacy`): declare the data types the app collects. AbsentMotion
   processes projects and media locally; confirm what (if anything) leaves the device — community
   uploads/downloads, update checks, crash reporting — and list each collected type with its purpose
   and tracking flag. Mirror the same declarations in the privacy nutrition label in App Store Connect.
5. **Export compliance**: answer the encryption question in App Store Connect. Standard HTTPS/file
   handling usually qualifies for the "export-exempt" answer; HTTPS alone is exempt, custom crypto
   would not be.
6. **Review readiness**:
   - Guideline 4.2 (minimum functionality): the app is a full editor, not a webview wrapper — fine.
   - Guideline 2.5.2 / 5.2.3: downloaded content is user projects, effects and presets, not executable
     code or competing-store listings. Community-shared projects/effects need the standard
     user-generated-content safeguards (filtering/reporting/blocking mechanisms and a contact method)
     to be described in the review notes if the community features ship enabled.
   - Guideline 5.1.1: account creation/deletion flows must match whatever sign-in the app offers.
7. **TestFlight first**: ship to TestFlight (internal + external beta) before the public submission,
   run the editor's smoke checks on a physical iPhone and iPad, then submit for review with release
   notes and a demo project attached.

## Code-side prerequisites still open

- Parity gaps tracked in `tools/parity_check.py` output (iOS screens without Swift counterparts) shrink
  the shipped feature set on iOS; the App Store build should be made from a tree where `verify` is green.
- The iOS build needs the same native stack as the other platforms (Skia + engine) through `ios/`'s
  Gradle setup; confirm the CI job produces a signed TestFlight build once the signing assets exist.
