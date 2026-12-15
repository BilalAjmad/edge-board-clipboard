# SideLine Clip AI — Publishing & Live Ads Guide

## Current Release
- **Version:** `2.0` (`versionCode = 5`)
- **Package ID:** `com.aistudio.clipboardmanager.plmwqx`
- **What's New Text:** Saved in `store-assets/whats-new.txt`

---

## Step 1: Set Required Secrets (MANDATORY for Live Ads & Signed Store Builds)
In **GitHub → Settings → Secrets and variables → Actions** (and in **AI Studio → Secrets** for local/preview builds), set:
- `STARTIO_APP_ID` — Your real numeric **Start.io App ID** from `portal.start.io` (without this, ads remain disabled).
- `RELEASE_KEYSTORE_BASE64` — Your base64-encoded upload keystore (`.jks`)
- `RELEASE_KEYSTORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`
- `GLITCHTIP_DSN` — Optional open-source GlitchTip DSN for crash/ANR telemetry.

---

## Step 2: Configure Start.io Developer Portal (`portal.start.io`)
1. Open **Start.io Portal → My Apps → Add New App** (or select your existing app).
2. Confirm the **Package Name** matches `com.aistudio.clipboardmanager.plmwqx` and copy the exact numeric **App ID** into `STARTIO_APP_ID`.
3. As soon as your listing is live on **Google Play** or **APKPure** (`https://apkpure.com/p/com.aistudio.clipboardmanager.plmwqx`), paste the live store URL into your Start.io app settings so Start.io serves full production fill (unlinked/unapproved apps receive frequent `NO FILL`).
4. Keep **Native** and **Interstitial** ad types enabled in Start.io Portal (do not disable them or set unrealistic eCPM floors, which block fill).
5. Publish `app-ads.txt` on your developer website domain (listed in Play Console / Start.io Portal) using Start.io's publisher line from `portal.start.io` to prevent DSP buyer blocks.

---

## Step 3: Store Compliance When Publishing (Play Console & APKPure)
1. In **Google Play Console → App content → Advertising ID**, select **Yes** (`com.google.android.gms.permission.AD_ID` is declared in `AndroidManifest.xml`).
2. In **Google Play Console → Data safety** & your Privacy Policy, disclose that Start.io collects Device/Advertising ID and diagnostic interaction data for advertising.
3. Keep **"Contains ads"** set to **Yes** in Play Console.

---

## Step 4: Build & Publish Release v2.0
1. Push to `main` (or run **Actions → Build SideLine Clip AI APK & AAB → Run workflow**).
2. Download the signed build from **Releases (`v2.0` / `latest`)**:
   - `SideLineClipAI-v2.0-release.apk` (for APKPure & direct APK updates)
   - `SideLineClipAI-v2.0-release.aab` (for Google Play upload)
   - `whats-new.txt`
3. Test the signed release APK on a **physical Android phone** (not an emulator) with active internet and Google Play Services—both **Native** ads and **Interstitial** ads load live once `STARTIO_APP_ID` is linked and approved.
