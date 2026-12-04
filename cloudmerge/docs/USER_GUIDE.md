# CloudMerge user guide

## বাংলায় দ্রুত শুরু (Bengali quick start)

1. `apk/CloudMerge-1.0.0.apk` ফোনে ইনস্টল করুন ("Install unknown apps" অনুমতি দিন)।
2. একবার Google Cloud সেটআপ করুন: [GOOGLE_CLOUD_SETUP.md](GOOGLE_CLOUD_SETUP.md)। এটি ছাড়া Google সাইন-ইন হবে না। প্রতিটি অ্যাকাউন্ট **Test users** তালিকায় যোগ করুন।
3. অ্যাপ খুলুন → **Accounts** → **Add Google account** → অ্যাকাউন্ট বাছুন → Google-এর সম্মতি স্ক্রিনে **Continue**। সব অ্যাকাউন্টের জন্য একই কাজ করুন।
4. **Home**-এ সব অ্যাকাউন্টের মোট জায়গা দেখবেন। **Files → Unified Drive**-এ সব Drive একসাথে একটি ড্রাইভ হিসেবে দেখা যায়।
5. আপলোড: Unified Drive-এ গিয়ে আপলোড বাটন চাপুন। অ্যাপ নিজেই সবচেয়ে বেশি খালি জায়গা আছে এমন অ্যাকাউন্ট বেছে নেয় (Settings-এ নিয়ম বদলানো যায়)।
6. এক Drive থেকে আরেক Drive-এ: ফাইল লং-প্রেস করে নির্বাচন → **Copy/Move to another account**। Move করলে কপি যাচাই (MD5) হওয়ার পরেই মূল ফাইল Drive-এর ট্র্যাশে যায়। ব্যর্থ হলে মূল ফাইল কখনো মোছে না।
7. **Transfers** ট্যাবে অগ্রগতি, গতি, বাকি সময় দেখুন; Pause/Resume/Retry/Cancel করুন।
8. বাংলা ভাষা: **Settings → Language → বাংলা**।

গোপনীয়তা: CloudMerge কখনো পাসওয়ার্ড চায় না, কোনো সার্ভারে ডেটা পাঠায় না, বিজ্ঞাপন বা অ্যানালিটিক্স নেই।

---

## 1. First start

1. Install the APK and complete the [Google Cloud setup](GOOGLE_CLOUD_SETUP.md) once.
2. Android 13+ asks for permission to show notifications. Allow it so you can see transfer progress.
3. **Accounts → Add Google account.** Android shows the Google accounts on the phone. You can add another one from that picker. Google then shows its own consent screen. CloudMerge never sees your password.
4. After an account connects, CloudMerge reads its quota and starts building a file index in the background. The index enables offline browsing, fast search and the analyzer.

## 2. Home

- **Combined storage:** total, used and available space across all included accounts. Accounts with unlimited storage count as unlimited.
- **Shortcuts:**
  - *Upload* and *Download* open the Unified Drive.
  - *Drive to Drive* opens Files, where you can pick an account.
  - *Analyzer* opens the storage analyzer.
- Active transfers, per-account usage, transfer statistics and recently opened files.

## 3. Files

The start page lists your sources:

| Source | What it is |
|---|---|
| **Unified Drive** | All included accounts merged. Folders with the same name appear once. Files with the same name in different accounts get a conflict badge. |
| Each account | That account's *My Drive*, plus Starred, Shared with me, Recent, Trash and Shared drives |
| **On this phone** | Phone folders you added with *Add a phone folder* (Android's folder picker; no storage permission needed) |
| Favourites / Bookmarks | Files and folders you marked |

**Actions:** tap to open, long-press to select (then *Select all* in the ⋮ menu). The selection bar and each item's ⋮ menu offer:
- Copy / Cut / Paste here (*Schedule for later* delays the start)
- Rename, Move to trash, Restore, Delete forever (asks first), Empty trash
- Download to phone, Copy or Move to another account
- Star, Favourite, Bookmark folder
- Share (send the file), Copy sharing link, Show QR code, Manage access (viewer, commenter or editor; anyone with the link)
- Open with…, Properties
- Compress to ZIP, Extract here

**View:** grid or list, sort by name, size, date or type, show hidden files. **Search** looks in all accounts at once; when you're offline it searches the file index.

**Uploading into the Unified Drive** asks *Upload to which account?* Choose *Automatic* (uses the allocation policy) or a specific account. Tick *Upload as chunked file* for files larger than any single account; this needs large-file chunking turned on in Settings.

**Sharing from other apps:** Share → CloudMerge, then choose the account. The file is uploaded to the root of the Unified Drive.

### Chunked and encrypted files

- A chunked file appears as one entry (`name.cmmanifest.json`, shown with the original name and size). Its parts are in a hidden `.cloudmerge-chunks` folder in each account. **Don't delete or edit the parts in the Drive app.** CloudMerge verifies every part with SHA-256 when it reassembles the file.
- If the local database is lost (reinstall), use **⋮ → Recover chunked files** in the Unified Drive to read the manifests back from Drive.
- Encrypted files (🔒) can only be opened by CloudMerge with your key. **Export your recovery key** (Settings → Security) and keep it safe. Without it, encrypted files cannot be recovered after a reinstall or on a new phone.

## 4. Viewer

Images (pinch to zoom), video and audio (streamed from Drive, with seeking), PDFs (up to 30 pages are rendered in the app), and text files (the first 1 MB). Google Docs, Sheets and Slides are previewed as PDF. Use *Open with…* to view anything else in another app.

## 5. Transfers

Tabs: **Active, Pending, Completed, Failed**. Each card shows the direction (for example *Copy · On this phone → Unified Drive (account)*), progress, speed and time left. You can **pause, resume, cancel or retry**. *Clear finished* removes completed and cancelled entries from the history.

What to expect:
- Transfers continue in the background with a notification and survive app restarts. Uploads resume where they stopped.
- Network errors are retried automatically (up to 8 times, waiting longer each time). Errors that need you, such as a full Drive or sign-in required, stop the job with a message.
- With **Wi-Fi only** on, jobs wait while you are on mobile data.
- Android 15 and newer limit background data transfers to about 6 hours a day. Opening the app lets them continue.

## 6. Accounts

For each account: storage bar, free space, status (*Connected* / *Sign-in required* / *Error*). Actions:
- **Rename** (display name in CloudMerge only)
- **Set as preferred**
- **Exclude from / include in unified drive**
- **Update file index**
- **Reconnect** (when Google needs you to sign in again)
- **Remove** (revokes CloudMerge's access; your Drive files stay)

## 7. Settings

| Section | Options |
|---|---|
| Appearance | Theme (System, Light, Dark, AMOLED black), dynamic colours, language (System, English, বাংলা) |
| Unified storage | Allocation policy (most free, least used, round robin, preferred, manual), space kept free in every account (default 512 MB), rules by file type, large-file chunking and chunk size |
| Transfers | Parallel transfers, Wi-Fi only, speed limit, fast server-side copy between accounts, moved originals to trash (or delete) |
| Backup | Phone folders to back up, photos/videos/documents/other, Wi-Fi only, charging only, interval, *Back up now*, restore. Backup is one-way and never deletes from Drive |
| Security | App lock (biometric / screen lock / PIN) and lock timeout; encrypt uploads; export and import the recovery key; **Secure logout** |
| Configuration | Export or import settings (JSON, contains no tokens) |
| About | Version, privacy policy, Google OAuth and Drive scope explanation |

## 8. Storage analyzer

Home → *Analyzer*. Shows usage by file type and per account, the largest files, duplicate files (same MD5 and size, including across accounts), empty folders, trash size and how much space could be reclaimed. **It only recommends; it never deletes.** *Update file index* refreshes the data.

**Balance storage** proposes moves from your fullest accounts to the emptiest. Nothing happens until you confirm. Each move is a normal verified transfer, and the originals go to Drive trash.

## 9. Troubleshooting

| Problem | Fix |
|---|---|
| Sign-in error 10 / `DEVELOPER_ERROR` | The OAuth client doesn't match the app. See [GOOGLE_CLOUD_SETUP.md](GOOGLE_CLOUD_SETUP.md). |
| "Access blocked" | Add that Google account as a Test user. |
| Account shows *Sign-in required* | Tap **Reconnect**. In Testing mode Google expires grants after about 7 days. |
| Transfer failed with *storageQuotaExceeded* | That account is full. Retry with another account or lower the reserve. |
| Transfer failed with a checksum mismatch | The copy didn't match, so the original was kept. Retry. |
| Unified total looks too small | Excluded accounts and accounts needing sign-in are not counted. |
