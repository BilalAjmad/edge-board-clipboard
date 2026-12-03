# SideLine Clip AI — Publishing & Update Guide

## Current Release
- **Version:** `1.2` (`versionCode = 3`)
- **Package ID:** `com.aistudio.clipboardmanager.plmwqx`
- **What's New Text:** Saved in `store-assets/whats-new.txt`

---

## Step 1: One-Time Keystore Setup (GitHub Private Repo)
1. Open your GitHub repository → **Actions** tab.
2. Run **Create Store Keystore (Private Repo Only)** once and download **`keystore-bundle`**.
3. Save `sideline-release.jks` safely (never lose this keystore—APKPure and Play Store require the exact same signing key for all future updates).

---

## Step 2: GitHub Actions Secrets
In **Settings → Secrets and variables → Actions**, verify these secrets are set:
- `RELEASE_KEYSTORE_BASE64`
- `RELEASE_KEYSTORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`
- `STARTIO_APP_ID` (your live Start.io App ID)

---

## Step 3: Run the Release Workflow for v1.2 APK & AAB
1. Push your updated code to GitHub (or open **Actions → Build SideLine Clip AI APK & AAB → Run workflow**).
2. Download the signed outputs from **Releases (`v1.2` / `latest`)** or **Workflow Artifacts (`SideLineClipAI-Update-Bundle-v1.2`)**:
   - `SideLineClipAI-v1.2-release.apk` (for APKPure & direct APK updates)
   - `SideLineClipAI-v1.2-release.aab` (for Google Play / APKPure AAB upload)
   - `whats-new.txt` (ready to paste into APKPure's **What's New** field)

---

## Step 4: Upload Update to APKPure & Stores
1. Open APKPure Developer Console → select **SideLine Clip AI** (`com.aistudio.clipboardmanager.plmwqx`) → **Upload New Version**.
2. Upload **`SideLineClipAI-v1.2-release.aab`** or **`SideLineClipAI-v1.2-release.apk`** (`versionCode 3` cleanly upgrades users on `1.1`).
3. Paste the text from `store-assets/whats-new.txt` into the **What's New / Update Notes** box and submit.
4. Keep your Privacy Policy URL (`docs/privacy-policy.html`) linked on store listings so live Start.io fill remains active.
