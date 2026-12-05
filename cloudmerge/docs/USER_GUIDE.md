# CloudMerge user guide

## বাংলায় দ্রুত শুরু (Bengali quick start)

1. `apk/CloudMerge-1.3.1.apk` ফোনে ইনস্টল করুন ("Install unknown apps" অনুমতি দিন)।
2. একবার Google Cloud সেটআপ করুন: [GOOGLE_CLOUD_SETUP.md](GOOGLE_CLOUD_SETUP.md)। এটি ছাড়া Google সাইন-ইন হবে না। প্রতিটি অ্যাকাউন্ট **Test users** তালিকায় যোগ করুন।
3. অ্যাপ খুলুন → **Accounts** → **Add Google account** → অ্যাকাউন্ট বাছুন → Google-এর সম্মতি স্ক্রিনে **Continue**। সব অ্যাকাউন্টের জন্য একই কাজ করুন।
4. **Home**-এ সব অ্যাকাউন্টের মোট জায়গা দেখবেন। **Files → Unified Drive**-এ সব Drive একসাথে একটি ড্রাইভ হিসেবে দেখা যায়।
5. আপলোড: Unified Drive-এ গিয়ে আপলোড বাটন চাপুন। অ্যাপ নিজেই সবচেয়ে বেশি খালি জায়গা আছে এমন অ্যাকাউন্ট বেছে নেয় (Settings-এ নিয়ম বদলানো যায়)।
6. এক Drive থেকে আরেক Drive-এ: ফাইল লং-প্রেস করে নির্বাচন → **Copy/Move to another account**। Move করলে কপি যাচাই (MD5) হওয়ার পরেই মূল ফাইল Drive-এর ট্র্যাশে যায়। ব্যর্থ হলে মূল ফাইল কখনো মোছে না।
7. **Transfers** ট্যাবে অগ্রগতি, গতি, বাকি সময় দেখুন; Pause/Resume/Retry/Cancel করুন।
8. বাংলা ভাষা: **Settings → Language → বাংলা**।

নতুন (1.1.0):
- **নিজের Google client:** Accounts → উপরের ⋮ মেনু → *Own Google client (advanced)*। এটি ঐচ্ছিক; সাধারণ ব্যবহারকারীর কিছু করতে হয় না। নিজের Google Cloud প্রজেক্টের "Desktop app" OAuth client-এর JSON ফাইলটি খুলুন (*Client JSON ফাইল খুলুন*), বা Client ID ও secret পেস্ট করুন। তারপর *Add* চাপলে ব্রাউজারে সাইন-ইন হয়; CloudMerge-এর ১০০-জনের সীমা আপনার জন্য প্রযোজ্য নয়। ধাপগুলো অ্যাপের *How to create one* পাতায় আছে।
- **Sync tasks:** Settings → *Sync tasks* → ফোনের ফোল্ডার ও Drive ফোল্ডার বাছুন; শুধু আপলোড, শুধু ডাউনলোড বা দুই দিকেই; কত সময় পরপর চলবে ঠিক করুন।
- **Files অ্যাপ:** Android-এর Files অ্যাপে "CloudMerge" দেখা যাবে। **Wi-Fi share:** Settings → *Files app & Wi-Fi share* → Start; একই Wi-Fi-এর কম্পিউটার থেকে দেখানো ঠিকানায় WebDAV দিয়ে যুক্ত হোন।
- **অন্যান্য ক্লাউড:** Settings → *Other clouds* → *Add cloud* → OneDrive/Dropbox/pCloud/Box (ব্রাউজারে সাইন-ইন) বা MEGA/SFTP/FTP/WebDAV (ফর্ম)। ফাইল ফোনে নামানো, আপলোড বা Unified Drive-এ কপি করা যায়।

নতুন (1.3.0):
- **অ্যাক্সেস বাছাই:** অ্যাকাউন্ট যোগ করার সময় *পুরো Drive* বা *শুধু CloudMerge-এর ফাইল* বাছুন। দ্বিতীয়টিতে Google কোনো সতর্কবার্তা দেখায় না, যে কেউ ব্যবহার করতে পারে; তবে Drive-এ আগে থেকে থাকা ফাইল দেখা যায় না। পরে Accounts → ⋮ থেকে বদলানো যায়।

নতুন (1.2.0):
- **Photo backup:** Settings → *Photo backup* → *Back up photos automatically* চালু করুন → ছবি পড়ার অনুমতি দিন। নতুন ছবি/ভিডিও নিজে থেকেই Unified Drive-এর `Photos/বছর/মাস` ফোল্ডারে যায়। চাইলে *Google Photos*-এ একটি অ্যাকাউন্ট বাছুন; প্রথমবার Google অনুমতি চাইবে। ফোন থেকে কিছু মোছা হয় না। Google Photos-এ পাঠাতে হলে Google Cloud প্রজেক্টে **Photos Library API** চালু থাকতে হবে।

গোপনীয়তা: CloudMerge কখনো Google পাসওয়ার্ড চায় না, কোনো সার্ভারে ডেটা পাঠায় না, বিজ্ঞাপন বা অ্যানালিটিক্স নেই।

---

## 1. First start

1. Install the APK and complete the [Google Cloud setup](GOOGLE_CLOUD_SETUP.md) once.
2. Android 13+ asks for permission to show notifications. Allow it so you can see transfer progress.
3. **Accounts → Add Google account.** If the build has browser sign-in (see GOOGLE_CLOUD_SETUP.md), choose *Sign in with the browser* to use any Google account without adding it to the phone. Otherwise Android shows the Google accounts on the phone, and you can add another one from that picker. Google then shows its own consent screen. CloudMerge never sees your password.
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

When you add an account you choose what CloudMerge may use:
- **Whole Drive:** see, copy and move every file. Until the developer gets Google's verification, Google shows an *unverified app* page (tap *Advanced → Go to CloudMerge*), and at most 100 people can use this.
- **Only CloudMerge's files:** uploads, photo backup, sync, backups and combined free space work, with no warning and no limit, but files from other apps or the web are not shown.

Switch later with ⋮ → *Switch to … access* (you sign in again).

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

## 7a. New in 1.1.0

### Your own Google client
Accounts → ⋮ menu → **Own Google client (advanced)**. This is optional; ordinary users never need it. In your Google Cloud project create an OAuth client of type **Desktop app**, enable the Drive API, then download its `client_secret_….json` and open it with **Open client JSON file** (or paste the Client ID and Client secret; the in-app guide lists every click). Then **Add account → Sign in with the browser**: your browser opens Google's sign-in, and CloudMerge receives the answer on `127.0.0.1` (PKCE-protected). Publish the consent screen to "In production" so Google doesn't expire the sign-in after 7 days. Accounts added this way keep a refresh token, encrypted on the phone.

### Sync tasks
Settings → **Sync tasks** → *Add*. Pick a phone folder and a Drive folder (Unified Drive or one account), a direction (upload, download, two-way), copy or mirror, and how often it runs (15 min minimum; optional Wi-Fi-only and charging-only). Deletions are only copied across when you switch on *Delete extras*. If a file changed on both sides, both versions are kept and the run reports a conflict. Every upload goes through the normal verified transfer queue.

### Files app and Wi-Fi share
- CloudMerge appears in Android's **Files** app and in every app's open/save picker. Saving a file there queues a verified upload. It is hidden while app lock is on.
- **Wi-Fi share** starts a WebDAV server on your Wi-Fi address. Connect from a computer on the same network with WinSCP, Cyberduck, rclone or a Linux file manager, using the shown user name and password. It is plain HTTP: use it only on a network you trust. Tap *Stop* when done.

### Other clouds
Settings → **Other clouds** → *Add cloud*. OneDrive, Dropbox, pCloud and Box open the provider's sign-in in your browser; MEGA, SFTP, FTP and WebDAV/Nextcloud ask for server and password. Tap a cloud to browse; a file's menu offers *Copy to Unified Drive*, *Download to phone* and *Delete*; the button uploads a phone file. This uses the bundled rclone program; the sign-ins are encrypted on the phone and removed by Secure logout. Not available on x86 emulators.

### Photo backup (1.2.0)
Settings → **Photo backup**. Turn on *Back up photos automatically* and allow access to photos and videos (choose *Allow all*; with *Select photos* only the chosen ones are visible). New photos and videos are backed up as soon as they appear, and at least every 6 hours:
- **Unified Drive** (on by default): into `Photos/<year>/<month>` (folder name changeable), through the normal verified transfer queue, so they are spread across your accounts.
- **Google Photos** (optional): pick one account. Google asks once for permission to *add* to its Photos library; CloudMerge cannot see or change anything already there. Google limits photos to 200 MB and videos to 20 GB.

Options: Wi-Fi only, while charging only, include videos, which albums (default: all), and whether to include photos taken before backup was turned on. Nothing is ever deleted from the phone. *Back up now* runs it immediately; *Reset* forgets what was backed up (files already uploaded stay).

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
