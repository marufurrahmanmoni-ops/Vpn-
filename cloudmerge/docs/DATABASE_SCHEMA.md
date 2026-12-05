# Database schema

CloudMerge stores everything locally in Room (SQLite). Nothing is synced to a server. The exact schema Room generates is checked in at `app/schemas/com.moni.cloudmerge.data.db.AppDatabase/1.json`. The tables below were generated from it.

| Table | Purpose |
|---|---|
| `accounts` | One row per connected Google account. `id` is the lower-cased e-mail. Holds quota, auth state, preferences and the Changes API page token |
| `cached_files` | Metadata index of Drive files (no content) for offline browsing, search and the analyzer |
| `favorites` | Favourites and bookmarks (`kind` = `FAVORITE` / `BOOKMARK`), pointing at a Drive file or a phone document |
| `recents` | Recently opened files |
| `transfers` | The persistent transfer queue and history (one row per file; folder jobs have child rows via `parentJobId`) |
| `chunk_manifests` | JSON manifests of chunked files (also stored in Drive) |
| `backup_folders` | Phone folders chosen for backup and their options |
| `backup_records` | What has already been backed up (incremental backup and duplicate prevention) |
| `backup_runs` | Backup history |

Not in Room: settings (DataStore `settings`, one JSON value), the wrapped file key (`no_backup/filekey.v1`), the PIN hash (`no_backup/pin.v1`), and copies of shared-in files waiting to upload (`no_backup/inbox/`). Access tokens are never stored on disk.

Notes:
- Android 10 ships SQLite 3.22, so the queries use `SUM(CASE …)` rather than `FILTER`.
- `transfers.status` is one of `QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED, WAITING`. Rows still `RUNNING` at start-up are re-queued.
- `transfers.uploadSessionUri` holds the resumable session so an upload continues after a restart.

Room database `cloudmerge.db`, version 1 (identity hash `85968ccda5a5d271ba154dd6807baea9`).

### `accounts`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | TEXT | no | PK |
| `email` | TEXT | no |  |
| `displayName` | TEXT | no |  |
| `photoUrl` | TEXT | yes |  |
| `quotaLimit` | INTEGER | yes |  |
| `quotaUsage` | INTEGER | no |  |
| `usageInDrive` | INTEGER | no |  |
| `usageInTrash` | INTEGER | no |  |
| `quotaUpdatedAt` | INTEGER | no |  |
| `authState` | TEXT | no |  |
| `preferred` | INTEGER | no |  |
| `excludedFromUnified` | INTEGER | no |  |
| `addedAt` | INTEGER | no |  |
| `lastSyncAt` | INTEGER | no |  |
| `changesPageToken` | TEXT | yes |  |
| `indexComplete` | INTEGER | no |  |
| `sortIndex` | INTEGER | no |  |
| `access` | TEXT | no | `FULL` (scope drive) or `LIMITED` (scope drive.file); added in v4, existing rows get `FULL` |

### `cached_files`

| Column | Type | Null | Key |
|---|---|---|---|
| `accountId` | TEXT | no | PK |
| `fileId` | TEXT | no | PK |
| `parentId` | TEXT | yes |  |
| `name` | TEXT | no |  |
| `mimeType` | TEXT | no |  |
| `size` | INTEGER | no |  |
| `modifiedTime` | INTEGER | no |  |
| `md5` | TEXT | yes |  |
| `starred` | INTEGER | no |  |
| `trashed` | INTEGER | no |  |
| `shared` | INTEGER | no |  |
| `ownedByMe` | INTEGER | no |  |
| `thumbnailLink` | TEXT | yes |  |
| `webViewLink` | TEXT | yes |  |
| `canCopy` | INTEGER | no |  |
| `canDownload` | INTEGER | no |  |
| `canEdit` | INTEGER | no |  |
| `chunkManifestId` | TEXT | yes |  |
| `encrypted` | INTEGER | no |  |
| `cachedAt` | INTEGER | no |  |

Index `index_cached_files_accountId_parentId` on (accountId, parentId)

Index `index_cached_files_name` on (name)

Index `index_cached_files_md5` on (md5)

Index `index_cached_files_size` on (size)

Index `index_cached_files_starred` on (starred)

### `favorites`

| Column | Type | Null | Key |
|---|---|---|---|
| `key` | TEXT | no | PK |
| `kind` | TEXT | no | PK |
| `sourceType` | TEXT | no |  |
| `accountId` | TEXT | yes |  |
| `fileId` | TEXT | yes |  |
| `parentId` | TEXT | yes |  |
| `treeUri` | TEXT | yes |  |
| `documentUri` | TEXT | yes |  |
| `name` | TEXT | no |  |
| `mimeType` | TEXT | no |  |
| `isFolder` | INTEGER | no |  |
| `size` | INTEGER | no |  |
| `addedAt` | INTEGER | no |  |

### `recents`

| Column | Type | Null | Key |
|---|---|---|---|
| `key` | TEXT | no | PK |
| `sourceType` | TEXT | no |  |
| `accountId` | TEXT | yes |  |
| `fileId` | TEXT | yes |  |
| `treeUri` | TEXT | yes |  |
| `documentUri` | TEXT | yes |  |
| `name` | TEXT | no |  |
| `mimeType` | TEXT | no |  |
| `size` | INTEGER | no |  |
| `openedAt` | INTEGER | no |  |

### `transfers`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | PK |
| `operation` | TEXT | no |  |
| `sourceType` | TEXT | no |  |
| `sourceAccountId` | TEXT | yes |  |
| `sourceRef` | TEXT | no |  |
| `sourceParentRef` | TEXT | yes |  |
| `sourceTreeUri` | TEXT | yes |  |
| `name` | TEXT | no |  |
| `mimeType` | TEXT | no |  |
| `isFolder` | INTEGER | no |  |
| `totalBytes` | INTEGER | no |  |
| `bytesDone` | INTEGER | no |  |
| `destType` | TEXT | no |  |
| `destAccountId` | TEXT | yes |  |
| `destParentRef` | TEXT | no |  |
| `destTreeUri` | TEXT | yes |  |
| `relativeDir` | TEXT | no |  |
| `manifestId` | TEXT | yes |  |
| `status` | TEXT | no |  |
| `error` | TEXT | yes |  |
| `uploadSessionUri` | TEXT | yes |  |
| `resultRef` | TEXT | yes |  |
| `sourceMd5` | TEXT | yes |  |
| `parentJobId` | INTEGER | yes |  |
| `chunked` | INTEGER | no |  |
| `encrypt` | INTEGER | no |  |
| `wifiOnly` | INTEGER | no |  |
| `attempts` | INTEGER | no |  |
| `speedBps` | INTEGER | no |  |
| `priority` | INTEGER | no |  |
| `scheduledAt` | INTEGER | no |  |
| `createdAt` | INTEGER | no |  |
| `updatedAt` | INTEGER | no |  |
| `finishedAt` | INTEGER | no |  |
| `origin` | TEXT | no |  |

Index `index_transfers_status` on (status)

Index `index_transfers_parentJobId` on (parentJobId)

Index `index_transfers_createdAt` on (createdAt)

### `chunk_manifests`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | TEXT | no | PK |
| `fileName` | TEXT | no |  |
| `totalSize` | INTEGER | no |  |
| `json` | TEXT | no |  |
| `complete` | INTEGER | no |  |
| `unifiedPath` | TEXT | no |  |
| `createdAt` | INTEGER | no |  |

### `backup_folders`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | PK |
| `treeUri` | TEXT | no |  |
| `label` | TEXT | no |  |
| `destUnifiedPath` | TEXT | no |  |
| `destAccountId` | TEXT | yes |  |
| `includeImages` | INTEGER | no |  |
| `includeVideos` | INTEGER | no |  |
| `includeDocuments` | INTEGER | no |  |
| `includeOther` | INTEGER | no |  |
| `enabled` | INTEGER | no |  |
| `lastRunAt` | INTEGER | no |  |
| `lastResult` | TEXT | yes |  |

### `backup_records`

| Column | Type | Null | Key |
|---|---|---|---|
| `folderId` | INTEGER | no | PK |
| `documentUri` | TEXT | no | PK |
| `relativePath` | TEXT | no |  |
| `size` | INTEGER | no |  |
| `lastModified` | INTEGER | no |  |
| `accountId` | TEXT | yes |  |
| `driveFileId` | TEXT | yes |  |
| `transferId` | INTEGER | yes |  |
| `backedUpAt` | INTEGER | no |  |

### `backup_runs`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | PK |
| `folderId` | INTEGER | no |  |
| `startedAt` | INTEGER | no |  |
| `finishedAt` | INTEGER | no |  |
| `scanned` | INTEGER | no |  |
| `queued` | INTEGER | no |  |
| `skipped` | INTEGER | no |  |
| `error` | TEXT | yes |  |

