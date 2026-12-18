# Session History — Walight

**Date:** 2026-12-18
**Project:** `walight` (`com.netcompss.walight`)
**Remote:** `https://github.com/hassoneli/walight.git`
**Branch / Commit:** `main` @ `1cb65db` (`1.0.5`)
**Current Version:** `versionCode = 105`, `versionName = "1.0.5"`

---

## Project Snapshot
- **Type:** Standalone Wear OS app (`android.hardware.type.watch`, `com.google.android.wearable.standalone = true`).
- **Purpose:** Unofficial third-party WhatsApp client for Wear OS (QR-code linked, 1:1 WhatsApp voice calling, archive folder, picture/screenshot attachments).
- **SDK & Stack:** `minSdk = 30`, `compileSdk = 36`, `targetSdk = 36`, Kotlin + Wear Compose, NDK `26.1.10909125` + CMake (`wa-core`).
- **Build & Packaging (`app/build.gradle.kts`):**
  - Release builds enable `isMinifyEnabled = true` and `isShrinkResources = true`.
  - ABI splits enabled for non-bundle tasks: `armeabi-v7a`, `arm64-v8a`, `x86_64` with `isUniversalApk = false` (all sharing the same `versionCode = 105`).
- **Recent Release Notes (`release_notes.txt`):**
  - `1.0.5`: Picture/screenshot attachments from the watch (optional caption, Screenshots filter); ABI-split APKs.
  - `1.0.4`: 1:1 WhatsApp voice calling (outgoing and incoming).
  - `1.0.3`: Archive folder support; QR code screen kept on.

---

## Conversation Summary

### 1. Question: APKMirror as hosting for Walight
> "what do you say about apkmirror as a hosting for this app?"

**Verdict:** Not a good fit as primary hosting—and likely wouldn't be accepted.

**Reasons:**
1. **Curated archive, not a general host:** APKMirror primarily mirrors free apps already on Google Play (or from well-known developers) so editors can verify signatures/provenance. New indie apps without a Play Store listing are routinely rejected during manual review.
2. **Unofficial WhatsApp client risk:** Every upload is manually reviewed. Using an unofficial WhatsApp protocol brings higher ToS/DMCA scrutiny and takedown risk.
3. **Slow release loop & no direct links:** Manual upload + review queue per release; download pages are ad-heavy HTML rather than direct `.apk` URLs (poor fit for automated update checks).
4. **Wear OS sideloading friction:** Standalone watch apps outside Play Store require sideloading via ADB or companion tools (e.g., Wear Installer 2, Bugjaeger). Direct `.apk` links are much smoother than navigating APKMirror pages.
5. **ABI splits:** `app/build.gradle.kts` emits 3 ABI-split APKs (`armeabi-v7a`, `arm64-v8a`, `x86_64`) with `isUniversalApk = false` and a shared `versionCode`. Uploading all 3 variants per release adds manual overhead, and users have to pick the right ABI.

**When APKMirror *does* make sense:** Only as a secondary mirror if Walight is already live on Google Play (for older versions or staged-rollout access).

**Recommended Alternatives:**
1. **GitHub Releases** (already using `hassoneli/walight`): Free, instant, direct `.apk` URLs, supports multiple ABI APKs + release notes, compatible with Obtainium. Use a separate public releases-only repo if the source repo is private.
2. **Self-hosted static / object storage** (e.g., Cloudflare Pages / R2): Full control, clean Wear OS install guide, easy `version.json` endpoint for an in-app "update available" banner.
3. **IzzyOnDroid / F-Droid** *(if open-source)*: IzzyOnDroid is simpler than F-Droid because it pulls prebuilt APKs from GitHub Releases without rebuilding the NDK/`wa-core` stack from scratch.
4. **Google Play** *(best install UX)*: Requires careful compliance around Play Store impersonation/branding policies and carries ToS/takedown risk as an unofficial WhatsApp client.

**Open Question Left Unanswered:**
- Whether Walight will stay closed-source and/or stay off Google Play (which determines whether GitHub Releases + optional landing page / `version.json` updater is the right next step).

---

## Workspace Notes (No Code Changes Made)
- No source files or version numbers were modified in this session.
- Uncommitted working-tree items already present before this session:
  - `D app/release/app-release.aab`
  - `?? app/release/baselineProfiles/`
- **Heads-up:** `.gitignore` currently contains unresolved Git merge conflict markers (`<<<<<<< HEAD` / `=======` / `>>>>>>> 16057157...`).
- **Heads-up:** `key2026_131314.jks` is present in the repo root (covered by `*.jks` in `.gitignore`, keep it untracked and back it up securely when moving machines).

---

## Suggested Next Steps on the New Machine
1. Decide on distribution model (open vs. closed source; off Play Store vs. on Play Store).
2. If using GitHub Releases (recommended default for off-Play): set up a release workflow (and optionally a tiny public releases-only repo if `walight` is private).
3. Consider adding `isUniversalApk = true` (or clear ABI labeling) in `app/build.gradle.kts` to reduce sideloading friction.
4. Resolve the leftover merge conflict markers in `.gitignore`.
