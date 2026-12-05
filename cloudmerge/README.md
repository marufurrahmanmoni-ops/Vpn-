# CloudMerge

CloudMerge is a native Android app that combines several Google Drive accounts into one **Unified Drive**. It works without a server: the app talks directly to the Google Drive API from your phone, so there is nothing to host and nothing to pay for.

- **Package:** `com.moni.cloudmerge` · **Version:** 1.1.0 · **Android:** 10 (API 29) to 17 (API 37)
- **Stack:** Kotlin, Jetpack Compose, Material 3, MVVM with clean layers, Hilt, Room, WorkManager, Coroutines/Flow, OkHttp, Drive REST API v3, Google Identity `AuthorizationClient`, Android Keystore, Storage Access Framework
- **Languages:** English and বাংলা (Bengali)

> **Before you can sign in**, Google must know about your copy of the app. Follow [docs/GOOGLE_CLOUD_SETUP.md](docs/GOOGLE_CLOUD_SETUP.md) once (about 10 minutes). Without that step, Google shows an error when you add an account. No app can skip this step, and CloudMerge does not try to.

## Install

1. Download [`apk/CloudMerge-1.3.1.apk`](apk/CloudMerge-1.3.1.apk) and check it against [`apk/SHA256SUMS.txt`](apk/SHA256SUMS.txt).
2. Open it on your phone and allow "Install unknown apps" for your browser or file manager when asked.
3. Do the Google Cloud setup in [docs/GOOGLE_CLOUD_SETUP.md](docs/GOOGLE_CLOUD_SETUP.md). The APK is signed with the development key in `keystore/`, whose SHA-1 is already filled in there.
4. Open CloudMerge → **Accounts** → **Add Google account**.

To build it yourself, see [docs/BUILD.md](docs/BUILD.md).

## Documentation

| Document | Contents |
|---|---|
| [docs/USER_GUIDE.md](docs/USER_GUIDE.md) | How to use every screen (English and Bengali quick start) |
| [docs/GOOGLE_CLOUD_SETUP.md](docs/GOOGLE_CLOUD_SETUP.md) | OAuth client, consent screen, test users, scopes and verification |
| [docs/PUBLISHING.md](docs/PUBLISHING.md) | Letting anyone sign in: publishing, the two access levels, Google verification and CASA |
| [docs/BUILD.md](docs/BUILD.md) | Debug and release builds, signing, tests, CI |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Layers, modules, the transfer engine and data-safety rules |
| [docs/DATABASE_SCHEMA.md](docs/DATABASE_SCHEMA.md) | Room tables and indices |
| [docs/PRIVACY_POLICY.md](docs/PRIVACY_POLICY.md) | Privacy policy (also shown inside the app) |

## Feature status

"Tested" means automated tests exercise it (see `app/src/test`). "Built" means the code is complete and compiles, and its screens render in the smoke test, but it was **not** run against the real Google API or on a real phone: the build machine has no device, emulator or Google account. Before relying on CloudMerge, try it with files you can afford to lose.

| Area | Feature | Status |
|---|---|---|
| Accounts | Add any number of accounts through Google's own consent screen. CloudMerge sets no limit; Google's limits are explained in [PUBLISHING.md](docs/PUBLISHING.md). | Built |
| | Quota per account, rename, remove (revokes access), reconnect, and a "needs sign-in" state when access expires | Built |
| | Token refresh: tokens are kept in memory only and re-requested from Google Play services; one retry on HTTP 401 | Tested (Drive client) |
| Unified storage | Combined total, used and free space; excluding accounts; marking one as preferred | Built |
| | Allocation policies: most free, least used, round robin, preferred, manual. Reserve kept free per account; redirects automatically when an account is full | Tested |
| | Rules by file type (for example, videos to account B) | Tested |
| | Merged folder view: same-named folders are shown as one, and duplicate file names are flagged | Tested |
| File manager | Unified, per-account, phone (SAF) folders; Starred, Shared with me, Recent, Trash, shared drives | Built |
| | Copy, cut, paste, move, rename, delete, restore, empty trash, multi-select, grid/list, sorting, search (Drive + offline index), favourites, bookmarks, recent files | Built |
| | Share links, QR codes, view and change permissions, open with other apps | Built |
| | Create and extract ZIP files (protected against zip-slip and zip bombs) | Tested (path safety) |
| Transfers | Phone → Drive, Drive → phone, Drive → Drive, phone → phone | Tested (engine end to end with a fake Drive) |
| | Drive → Drive within one account uses a server-side copy or move; across accounts it uses a temporary read-only share plus a server copy, falling back to streaming | Tested |
| | Resumable uploads (persisted session, resume after restart) and resumed downloads | Tested (Drive client) |
| | Move = copy, **verify** (size + MD5), then trash the original. The source is never touched if anything fails | Tested |
| | Google Docs/Sheets/Slides: exported and converted back to the same type (Drive limits exports to 10 MB) | Built |
| | Queue with pause, resume, retry, cancel; speed, ETA, history; Wi-Fi-only; scheduled start; background work with notification; limit on parallel transfers; speed limit | Built (queue queries tested) |
| | Backoff on 429, 5xx and rate-limit 403s, honouring Retry-After | Tested |
| Large files | Optional chunking across accounts with a manifest file and SHA-256 per chunk; rebuilding manifests from Drive | Tested (planner, manifest) |
| Media | Image viewer (zoom), video/audio streaming with HTTP Range, PDF and text preview | Built |
| Analyzer | Usage by type and account, largest files, duplicates (MD5), empty folders, trash, recommendations. **It never deletes anything** | Tested |
| | Storage balancing: proposes moves and runs them only after you confirm | Tested (planner) |
| Backup | Phone folders → Unified Drive: photos, videos, documents; Wi-Fi-only and charging-only; incremental; one-way | Tested (planner) |
| Security | Official Google sign-in only; never asks for or stores passwords | Built |
| | Tokens never written to disk or logs (log redaction) | Tested |
| | App lock with biometrics, device credential or PIN (PBKDF2, Keystore-encrypted, backoff after 5 wrong tries) | Built |
| | Optional AES-256-GCM encryption before upload; key wrapped by Android Keystore; exportable recovery key (PBKDF2-SHA256, 310 000 iterations) | Tested (crypto format) |
| | HTTPS only (no cleartext), no analytics, no ads, minimal permissions, app data excluded from backups, secure logout | Built |
| UI | 5 tabs (Home, Files, Transfers, Accounts, Settings); light, dark, AMOLED, Material You; English and Bengali | Smoke-tested |
| Access level | Per account: **Whole Drive** (`drive`) or **Only CloudMerge's files** (`drive.file`, no Google verification needed, no user limit). Chosen when adding an account; switch in Accounts › ⋮. Shared drives are hidden for limited accounts | Tested (requested scopes; stored per account; database upgrade keeps old accounts on whole Drive; add-account dialog). Real Google consent: Built |
| Own Google client | Sign in through the browser with an OAuth client from **your own** Google Cloud project (set up by opening the `client_secret_….json` downloaded from Google Cloud Console, or by pasting ID and secret; each account keeps the client it signed in with) (loopback redirect on 127.0.0.1, PKCE S256), like rclone. CloudMerge's 100-user Testing limit then doesn't apply to you. The refresh token is stored on the phone, encrypted with an Android Keystore key, and is revoked on remove / secure logout | Tested (OAuth flow against a local fake Google; PKCE golden value; token refresh, rotation, `invalid_grant` → reconnect). Real Google sign-in: Built |
| Sync tasks | Phone folder ↔ Unified Drive or one account's folder: upload-only, download-only or two-way; copy or mirror (deletes extras only when you switch it on); conflicts kept as both versions; schedule every N minutes/hours with Wi-Fi/charging conditions; run history | Tested (planner: 16 cases; bookkeeping with fake Drive) |
| Files app | CloudMerge appears in Android's Files app and every "Open/Save" picker: Unified Drive and each account; open (seekable streaming), save (queued verified upload), new folder, rename, delete (to trash). Off while app lock is on | Built (path tree tested) |
| Wi-Fi share | WebDAV server on the phone's Wi-Fi address only, with user name + random password (lockout after 10 wrong tries), read-only option; for computers on the same network | Tested (WebDAV protocol: PROPFIND, Range GET, PUT, MOVE, auth, lockout) |
| Other clouds | OneDrive, Dropbox, pCloud, Box (browser sign-in), MEGA, SFTP, FTP, WebDAV/Nextcloud through the bundled, unmodified **rclone v1.76.0**: browse, download to phone, upload, new folder, delete, copy into the Unified Drive | Tested with the real rclone program on local storage (encrypted config, copy with progress, list, rename, delete, errors). **Real provider sign-ins and the Android build of rclone were not tested** (no device or provider accounts) |
| Photo backup | New photos and videos are backed up automatically as they appear in the gallery (MediaStore watch + every 6 h), like Google Photos: to the Unified Drive in `Photos/<year>/<month>` (spread across accounts, verified transfers) and/or to one account's **Google Photos** library (Photos Library API, `photoslibrary.appendonly`, resumable uploads). Wi-Fi-only / charging-only, videos on/off, album choice, existing photos optional; nothing is deleted from the phone | Tested (planner; end to end against fake Drive and fake Google Photos: month folders, byte-exact uploads, no re-upload, edited photo re-uploaded, refused item not retried, missing consent stops quietly). **Real gallery and real Google Photos uploads were not tested on a device** |
| Advanced | Shared-with-me and shared drives, starred files, speed limits, config export/import, chunk manifest recovery | Built |

### Not included, and why

| Requested | Status |
|---|---|
| Google Drive through rclone | Not used: Google Drive is handled by CloudMerge itself. Files uploaded with CloudMerge are ordinary Drive files that rclone can read with its own login. Chunked and encrypted files can only be reassembled or decrypted by CloudMerge. |
| x86 / x86_64 devices | rclone is built for ARM phones only, so *Other clouds* shows "not included" on x86 emulators. Everything else works. |
| Delete propagation in **Backup** | Backup stays one-way and never deletes from Drive. Use a **Sync task** (mirror or two-way) for that. |
| Chunking + encryption together | Not supported. A file is either chunked or encrypted. |
| Drive → Drive move of a file larger than any single account | Not supported directly. Download it, then upload it with chunking. |

## Known limitations

- **Google's rules apply.** Whole-Drive access (`drive`) is a *restricted* scope: until Google verifies the app (with a yearly CASA security assessment) at most 100 people can grant it, and they see an "unverified app" warning. Accounts added with *Only CloudMerge's files* (`drive.file`) have neither limit, but they can't see files CloudMerge did not create. How to open the app to everyone: [PUBLISHING.md](docs/PUBLISHING.md).
- **Accounts on the phone or in the browser.** Google Play services lists only accounts in system Settings → Accounts; *Sign in with the browser* works with any account.
- **Background limits.** Android 15+ limits data-sync foreground work to about 6 hours a day. Long queues continue the next day or when you open the app.
- **Encrypted uploads restart** after an interruption instead of resuming (the encryption nonce must never be reused).
- **Shared-in files** (Share → CloudMerge) are copied into private app storage first, then uploaded and deleted. Copies of failed uploads are removed after 14 days.
- **API quotas.** Drive's per-user and per-project quotas apply. CloudMerge backs off and retries, but huge jobs can take time.
- **APK size.** The bundled rclone (ARM 64-bit and 32-bit) makes the APK about 63 MB; installed, the 64-bit copy takes about 80 MB.
- **Other clouds use rclone's own app registrations** with OneDrive, Dropbox, pCloud and Box. Those providers can change or rate-limit them; CloudMerge does not control that.
- **Wi-Fi share is plain HTTP.** Use it only on a network you trust.
- **Thumbnails** are loaded from Google's thumbnail links, which are short-lived.

## Project layout

```
cloudmerge/
├── app/src/main/java/com/moni/cloudmerge/
│   ├── core/        crypto (AES-GCM streams, Keystore), net (backoff, throttle), util
│   ├── domain/      pure Kotlin: models, allocation, chunking, analysis, transfer types
│   ├── data/        Drive client, Room, auth, repositories, transfer engine, workers, backup, sync, security
│   ├── di/          Hilt modules
│   └── ui/          Compose screens + ViewModels
├── app/src/test/    unit, Robolectric, MockWebServer and end-to-end tests (124)
├── app/schemas/     Room schema (generated)
├── docs/            documentation
├── keystore/        development signing key (public on purpose — see BUILD.md)
├── tools/           Google Cloud setup helper, rclone build script
└── apk/             prebuilt APK + checksum
```

## Developer

Md. Marufur Rahman Moni (also shown in the app under Settings → About).

## License

Same as the repository (see `../LICENSE`).
