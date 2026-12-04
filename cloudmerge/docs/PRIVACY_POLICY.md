# CloudMerge Privacy Policy

_Last updated: 4 December 2026 · applies to CloudMerge 1.0.0 (`com.moni.cloudmerge`)_

CloudMerge is a file manager that lets you use several Google Drive accounts together. It has **no server**. The developer receives no information about you, your accounts or your files.

## What the app accesses, and why

| Data | Why | Where it goes |
|---|---|---|
| Google Drive files and metadata (scope `https://www.googleapis.com/auth/drive`) | To list, open, upload, download, copy, move, share, trash and analyse the files you choose, across your accounts | Only between your phone and Google's servers (`googleapis.com`) over HTTPS |
| Your Google account e-mail, name and photo (scopes `email`, `profile`) | To label your connected accounts | Stored on your phone only |
| Files and folders you pick on your phone (Storage Access Framework) | To upload, back up, download into or zip/unzip them | Read or written on your phone; uploaded only to your own Drive accounts |
| Biometric / screen-lock result | To unlock the app, if you enable app lock | Handled by Android; CloudMerge only receives "success" |

CloudMerge's use of information received from Google APIs follows the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements.

## What the app does not do

- It never asks for, sees or stores your Google password. Sign-in uses Google's own authorization screen.
- It does not use analytics, advertising, crash reporting or tracking SDKs, and it sells or shares no data.
- It does not send your data to any third party or to the developer.
- It does not use Google user data to develop or train AI/ML models.
- It does not read files on your phone that you have not picked.

## Storage on your phone

- Access tokens are kept **in memory only** and are never written to disk or logs.
- Settings, the file-metadata index, favourites, the transfer queue and backup records are kept in the app's private storage. They are **excluded from Android cloud backup and device transfer**.
- If you enable encryption, files are encrypted on the phone with AES-256-GCM before upload. The key is protected by the Android Keystore, and only a recovery key that you export can restore it on another device.
- Files shared into CloudMerge from other apps are copied into private storage until uploaded, then deleted. Leftover copies are removed after 14 days.

## Sharing you initiate

If you create a share link or add a person to a file, Google Drive makes that change because you asked for it. When CloudMerge copies a file between two of **your** accounts, it may briefly share the file read-only with your other account, without an e-mail, and remove that share as soon as the copy is done.

## Your control

- **Remove an account** in CloudMerge to revoke its access with Google and delete its local data.
- **Settings → Secure logout** revokes all accounts and erases all CloudMerge data on the phone. Your Drive files are not deleted.
- You can also revoke access at <https://myaccount.google.com/connections>.
- Uninstalling the app deletes all local data.

## Children

CloudMerge is not directed at children under 13.

## Changes

Changes to this policy will be published in the app's repository with a new date.

## Contact

Open an issue in the GitHub repository that distributes CloudMerge.
