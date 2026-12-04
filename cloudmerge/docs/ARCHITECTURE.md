# Architecture

CloudMerge is a single-module Android app arranged in clean-architecture layers. Dependencies point inward: `ui → data → domain/core`. `domain` is pure Kotlin with no Android imports, which is why most of its logic is unit-tested on the JVM.

```
┌──────────────────────────── ui (Compose + ViewModels, Hilt) ───────────────────────────┐
│ nav/AppRoot (5 tabs)  home  files  transfers  accounts  settings  viewer  analyzer     │
│ lock  info  common (components)  theme                                                 │
└───────────────┬─────────────────────────────────────────────────────────────────────────┘
                │ StateFlow / suspend calls
┌───────────────▼──────────────────────── data ──────────────────────────────────────────┐
│ auth/GoogleAuthManager ── TokenProvider ──► drive/DriveApi (OkHttp, REST v3)           │
│ repo/  AccountRepository  CloudFileRepository  LocalFileRepository (SAF)               │
│        LibraryRepository  FileOpener                                                   │
│ transfer/ TransferRepository → Room queue → TransferWorker → TransferEngine            │
│ backup/ BackupWorker   sync/ IndexSync (Changes API)   security/ SecurityRepository    │
│ crypto/FileKeyStore   settings/SettingsRepository (DataStore)   db/ Room               │
└───────────────┬─────────────────────────────────────────────────────────────────────────┘
┌───────────────▼──────── domain (pure) ─────────┐  ┌──────────── core ──────────────────┐
│ model  allocation (AllocationEngine,           │  │ crypto: StreamCrypto, Keystore,    │
│ BalancePlanner)  chunking  analysis  transfer  │  │ hashing   net: Backoff, Throttle   │
└────────────────────────────────────────────────┘  │ util: Format, SafeLog              │
                                                    └────────────────────────────────────┘
```

## Authentication

- `GoogleAuthManager` uses Google Identity Services' `AuthorizationClient` with scopes `drive`, `email` and `profile`. Adding an account calls `authorize()` with `SELECT_ACCOUNT`. If Google needs consent, the returned `PendingIntent` is launched and the result is read with `getAuthorizationResultFromIntent`.
- **No refresh tokens and no client secret** exist in the app. Access tokens (about 1 hour) are cached **in memory only**, per account, for 45 minutes. A per-account `Mutex` prevents parallel refreshes. Expired or revoked access marks the account `NEEDS_REAUTH`, and the UI offers **Reconnect**.
- `DriveApi.execute` retries an HTTP 401 once with a fresh token (after `clearToken`), then throws `ReauthRequiredException`.
- Removing an account calls `revokeAccess` and deletes its cached index. **Secure logout** revokes every account and wipes the database, caches, keys, PIN and Keystore key.

## Drive client (`data/drive/DriveApi.kt`)

Thin, typed wrapper over REST v3 with kotlinx.serialization:

- Retries: `Backoff` uses exponential backoff with full jitter (base 1 s, cap 64 s, 6 attempts). It honours `Retry-After` and retries on 408, 429, 5xx and the 403 reasons `rateLimitExceeded`, `userRateLimitExceeded`, `backendError` and `sharingRateLimitExceeded`.
- Uploads use the resumable protocol. Chunks are multiples of 256 KiB, the session URI is saved in the transfer row, and `queryUpload` (`bytes */total`) learns the server offset after a restart. HTTP 308 + `Range` → next offset.
- Downloads use `alt=media` with `Range`, both to resume and for media streaming.
- `supportsAllDrives=true` is set everywhere, so shared drives work.

## Unified Drive

The Unified Drive is a *view*, not a copy. `CloudFileRepository.listUnified(path)` resolves `path` in every included account in parallel. `mergeUnified` shows same-named folders once (with all their sources) and flags same-named files as conflicts. Writing into the Unified Drive calls `ensurePath` in the account chosen by the allocator, creating missing folders under a mutex.

### Allocation (`domain/allocation`)

`AllocationEngine.choose` is pure and deterministic:
1. A manual choice, if it fits.
2. A file-type rule, if it fits.
3. Otherwise the policy (`MOST_FREE`, `LEAST_USED`, `ROUND_ROBIN`, `PREFERRED`).

"Fits" means `limit − usage − pendingBytes − reserve ≥ size`. `pendingBytes` comes from queued uploads (`TransferDao.pendingBytesByAccount`), so parallel uploads can't overcommit an account. If no single account fits, the result is `NoSingleAccount(totalFree)`, and the engine switches to chunking when that is enabled.

`BalancePlanner` proposes moves from the fullest account to the emptiest until all accounts are within 5 % of the mean. It runs nothing itself: the UI asks for confirmation, then enqueues verified MOVE transfers.

## Transfer engine

```
UI ─enqueue()─► Room `transfers` (persistent queue, folder rows expanded into children)
                     │
TransferScheduler.kick() ── unique WorkManager work (APPEND_OR_REPLACE, network constraint)
                     │
TransferWorker (foreground, type dataSync) ── N parallel slots (Semaphore) ──► TransferEngine.execute(job)
```

| Source → destination | Strategy |
|---|---|
| Phone → Drive/Unified | Resolve or allocate the account (persisted in the row), `ensurePath`, resumable upload with inline MD5 |
| Drive → Drive, same account | Server-side `files.update` (move) or `files.copy` — no bytes through the phone |
| Drive → Drive, other account | Temporary reader permission (no e-mail) → `files.copy` as the destination account → permission removed in `finally`. If that is impossible, the file is streamed (download → resumable upload) |
| Google Docs/Sheets/Slides | Exported (docx/xlsx/pptx; drawings as png) and uploaded with conversion back to the Google type |
| Drive → phone | Ranged download, resumable, MD5-checked, decrypted if encrypted |
| Too big for one account | `ChunkPlanner` splits it across accounts; chunk files in `.cloudmerge-chunks`, a visible `<name>.cmmanifest.json`, SHA-256 per chunk, manifest also stored in Room |

**Data-safety rules** (covered by `TransferEngineIntegrationTest`):
1. An upload is complete only when Drive's `md5Checksum` equals the MD5 computed while streaming. Size is checked too.
2. A **move** deletes the source only after the destination copy has been re-read from Drive and its size and MD5 match. Google files have no checksum, so for them the copy must exist and be readable. By default the original goes to **Drive trash**, which can be restored for 30 days.
3. Any exception leaves the source untouched. A failed job keeps its error and can be retried. IOExceptions are retried automatically up to 8 times, each after a longer wait.
4. Encrypted uploads restart from zero after an interruption, because GCM nonces must never be reused with different data.

Progress is written at most every 700 ms. Pause and cancel are status changes in Room that the engine checks between chunks (`TransferInterrupted`). Jobs left `RUNNING` by a killed process are re-queued at worker start and resume from the saved upload session.

## Encryption (`core/crypto/StreamCrypto.kt`)

Format `CME1`: a 16-byte header (magic, segment size, 7-byte random nonce prefix), followed by segments of 64 KiB plaintext, each sealed with AES-256-GCM. The nonce is the prefix plus the segment index. The AAD is the header plus a "last segment" flag, so reordering, truncating or appending segments is detected. The output size is deterministic (`encryptedSize`), which lets resumable uploads declare their total.

The 256-bit file key is wrapped by a non-exportable Android Keystore key (`KeystoreCipher`) and stored in `noBackupFilesDir`. The user can export a recovery key, `CMKEY1:<iterations>:<base64>`: the file key encrypted with a PBKDF2-SHA256 key derived from a passphrase (310 000 iterations).

## Index and offline cache

`IndexSync` builds a metadata index per account in `cached_files`. It takes the Changes API start token first, then lists everything, so no change is lost. After that it applies `changes.list` every 6 hours (WorkManager) or on demand. Listings fall back to the cache when offline. Search tries Drive first and falls back to the index. The analyzer reads only the index.

## Backup

A periodic `BackupWorker` uses the user's constraints (Wi-Fi, charging). It walks each SAF folder and enqueues new or changed files: a file counts as changed when no `backup_records` row matches its size and modification time. It writes into a Unified path such as `CloudMerge Backup/<folder>`. It is one-way and never deletes from Drive.

## Security

- `allowBackup=false` and data extraction rules exclude everything. Cleartext traffic is disabled. TLS uses OkHttp's `RESTRICTED_TLS` / `MODERN_TLS` specs.
- `SafeLog` redacts bearer tokens, `ya29.` tokens, `access_token`, `upload_id` and e-mail addresses. R8 strips `Log.v/d/i` in release builds. No HTTP logging interceptor is used.
- App lock: a BiometricPrompt (biometric or device credential) or a PIN (PBKDF2 with 120 000 iterations, salted, the hash encrypted by Keystore, increasing lockout after 5 failures). The app locks again after a configurable time in the background (`ProcessLifecycleOwner`).
- Permissions are limited to network, notifications, data-sync foreground service and biometric. Storage access is through SAF only, with no storage permission.

## Testing

| Test | Kind | Covers |
|---|---|---|
| `AllocationEngineTest` | JVM | All policies, reserve, redirect, type rules, pending bytes, balancing |
| `ChunkingTest` | JVM | 20 GB across 3 accounts, minimum chunk size, manifest JSON and validation |
| `StreamCryptoTest` | JVM | Round trips, sizes, tamper/truncation/wrong key, skip, recovery key |
| `NetUtilTest` | JVM | Retry rules, backoff bounds, throttle, speed/ETA, digests |
| `DriveApiTest` | MockWebServer | Parsing, auth header, 429/503/403 retry, 401 refresh → reauth, resumable 308 handling, query escaping |
| `PureLogicTest` | JVM | Unified merge, zip-slip, file names, backup planner, analyzer |
| `RobolectricTest` | Robolectric + Room | Queue SQL (priority, schedule, pending bytes, totals with CASE), search escaping, log redaction |
| `TransferEngineIntegrationTest` | Robolectric + Room + fake Drive server | Upload verification, corrupted upload, cross-account move/copy, temporary share removal, failed move keeps source, inbox cleanup |
| `AppSmokeTest` | Robolectric + Compose + Hilt | App starts; all tabs, the privacy screen and About (developer) render |

Not covered by automation: real Google sign-in, real Drive quota behaviour, WorkManager foreground execution on a device, the biometric prompt, and SAF providers from other apps.
