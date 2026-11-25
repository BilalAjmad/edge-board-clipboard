# SideLine Clip AI — Ultra-Simple Publishing Guide ($0 Cost)

Your repository (`edge-board-clipboard`) is **Private**, which keeps your code safe and unlocks 1-click keystore generation on GitHub.

---

## Step 1: 1-Click Keystore Creation (Zero Commands Needed)
1. Open your GitHub repo → click the **Actions** tab.
2. On the left, click **Create Store Keystore (Private Repo Only)** → click **Run workflow**.
3. Wait ~20 seconds, open the completed run, scroll down to **Artifacts**, and download **`keystore-bundle`**.
4. Open **`SECRETS_TO_PASTE.txt`** inside the zip (and save **`sideline-release.jks`** safely on your Google Drive/PC!).

---

## Step 2: Paste 7 Secrets in GitHub (One-Time Setup)
In your GitHub repo (seen in your screenshot left menu: **Settings → Secrets and variables → Actions → New repository secret**), add:

- From **`SECRETS_TO_PASTE.txt`**:
  - `RELEASE_KEYSTORE_BASE64`
  - `RELEASE_KEYSTORE_PASSWORD`
  - `RELEASE_KEY_ALIAS` (`sideline`)
  - `RELEASE_KEY_PASSWORD`
- From your **Google AdMob** account:
  - `ADMOB_APP_ID` (`ca-app-pub-...~...`)
  - `ADMOB_NATIVE_ID` (`ca-app-pub-.../...`)
  - `ADMOB_INTERSTITIAL_ID` (`ca-app-pub-.../...`)

Then go to **Actions → Build SideLine Clip AI APK & AAB → Run workflow** (or push any update) and download **`SideLineClipAI-release.apk`** from **Releases → Latest** (or from Artifacts).

---

## Step 3: Free ($0) Privacy Policy URL (Because Private Repos Charge for Pages)
Do NOT upgrade GitHub! Pick either **$0** method:
- **Method A (Fastest — Google Sites, 1 minute):** Go to `sites.google.com`, paste the Privacy Policy text from `docs/privacy-policy.html` (or the app's **About & Privacy** screen), click **Publish**, and copy that free `https://sites.google.com/...` URL.
- **Method B (Free Public Repo on GitHub):** Create a new **Public** repo (e.g. `sideline-privacy`), upload `docs/privacy-policy.html` renamed to `index.html`, and enable **Settings → Pages** there for **$0**.

---

## Step 4: Publish Free & Serve AdMob Ads Everywhere
1. **Samsung Galaxy Store ($0 fee):** Upload **`SideLineClipAI-release.apk`** at `seller.samsungapps.com` with your free Privacy Policy URL.
2. **Link in Google AdMob:** Once live on Samsung Galaxy Store, go to **AdMob → Apps → SideLine Clip AI → App settings → App stores → Link Samsung Galaxy Store**. When AdMob marks it **"Ready"**, live ads turn on automatically.
3. **Upload the Exact Same APK to Uptodown & Softonic:** Submit that same **`SideLineClipAI-release.apk`** (`com.aistudio.clipboardmanager.plmwqx`) to **Uptodown**, **Softonic**, and **Xiaomi GetApps**—every download shares the exact same live AdMob ads into your AdMob account.
