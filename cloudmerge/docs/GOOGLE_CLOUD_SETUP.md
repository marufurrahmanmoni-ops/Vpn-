# Google Cloud and OAuth setup

CloudMerge has no server and no client secret. Google decides whether to let the app request Drive access by matching **package name + signing certificate SHA-1** against an *Android OAuth client* in a Google Cloud project that has the Drive API enabled. You create that client once.

Why this can't be fully automatic: Google requires the project owner to sign in to Google Cloud and accept its terms. Google also offers no command-line tool or API for creating Android OAuth clients or the consent screen's "Data access" settings. `tools/setup-google-cloud.sh` automates the parts that can be automated: creating the project and enabling the Drive API. It then prints the exact values for the remaining clicks.

## Values you need

| Field | Value |
|---|---|
| Package name | `com.moni.cloudmerge` |
| SHA-1 (prebuilt APK and debug builds, key in `keystore/dev-debug.keystore`) | `56:C7:34:5C:82:2A:9D:7C:48:EB:B9:FE:80:63:C7:C1:B4:DB:61:AA` |
| SHA-256 (same key) | `E7:A9:0E:B7:FF:95:83:03:12:FE:A4:96:D7:E5:C5:77:B1:C2:5E:98:EF:95:4F:EF:A6:97:1C:58:44:ED:76:45` |
| Scopes | `https://www.googleapis.com/auth/drive` (whole Drive) or `https://www.googleapis.com/auth/drive.file` (limited), `email`, `profile` (`openid`) |

If you sign with your own release key, add a second Android client with that key's SHA-1. Print it with `keytool -list -v -keystore your.jks -alias your-alias`.

## Step 1 — project and Drive API (scripted)

On any computer with the [gcloud CLI](https://cloud.google.com/sdk/docs/install):

```bash
cd cloudmerge
./tools/setup-google-cloud.sh            # creates project "cloudmerge-<random>" and enables the Drive API
./tools/setup-google-cloud.sh my-project # or uses an existing project
```

The script runs `gcloud auth login` if needed and asks before it creates anything.

Manual alternative: in [console.cloud.google.com](https://console.cloud.google.com), create a project, then go to **APIs & Services → Library → Google Drive API → Enable**.

## Step 2 — Google Auth Platform (Console)

Open **Google Auth Platform** in the project (`https://console.cloud.google.com/auth/overview?project=<id>`).

1. **Branding:** app name `CloudMerge`, your support e-mail, developer contact e-mail. Save.
2. **Audience:** user type **External**, publishing status **Testing**. Under **Test users**, add every Google account you want to connect (up to 100).
3. **Data access → Add or remove scopes:** add `.../auth/drive`, `.../auth/drive.file`, `.../auth/userinfo.email`, `.../auth/userinfo.profile`. Save. (`drive.file` is used by accounts added with *Only CloudMerge's files*.)
4. **Clients → Create client:** type **Android**, package name `com.moni.cloudmerge`, SHA-1 from the table above. Create.

No client ID has to be copied into the app. Google matches the package and certificate. Changes can take a few minutes to apply.

## Step 3 — sign in

On the phone: CloudMerge → **Accounts → Add Google account** → choose the account → Google's consent screen → **Continue**. Repeat for every account.

| Error | Meaning / fix |
|---|---|
| `DEVELOPER_ERROR` / error 10 | Package or SHA-1 doesn't match an Android client, or the Drive API isn't enabled in that project. Check Step 2.4 and wait 5 minutes. |
| "Access blocked: app has not completed verification" | The account is not in **Test users**. |
| "Google hasn't verified this app" | Normal in Testing mode. Choose **Continue**. |
| An account shows **Needs sign-in** after about a week | Testing-mode grants for restricted scopes can expire. Tap **Reconnect**. |

## Optional — sign in without adding accounts to the phone

Google Play services only offers accounts that are already in the phone's Settings → Accounts. To let users sign in with **any** Google account straight from CloudMerge (in the browser), give the build one extra client. This is done once by whoever builds the APK; users do nothing.

1. In the same project: **Google Auth Platform → Clients → Create client**, type **Desktop app**, name it "CloudMerge browser sign-in". Create.
2. Copy its **Client ID** and **Client secret** into `cloudmerge/oauth.properties`:
   ```properties
   browserClientId=123456789-abc.apps.googleusercontent.com
   browserClientSecret=GOCSPX-...
   ```
   (or pass `-PbrowserClientId=… -PbrowserClientSecret=…` to Gradle). The file is git-ignored: GitHub push protection refuses OAuth secrets in commits. For CI, add them as repository secrets `CM_BROWSER_CLIENT_ID` and `CM_BROWSER_CLIENT_SECRET` (Settings → Secrets and variables → Actions). Google treats an installed app's client secret as non-confidential (it ships inside every APK), but keeping it out of the source is still tidier. The consent screen, test users and scopes are shared with the Android client.
3. Rebuild. **Add account** now offers *Sign in with the browser (any Google account)* next to the phone's account list. The browser opens Google's own sign-in page; CloudMerge receives the answer on `127.0.0.1` with PKCE and stores a refresh token encrypted with the Android Keystore.

In Testing mode the same rules apply as above: each account must be a test user, and Google expires these sign-ins after about 7 days (tap **Reconnect**). Publishing removes the 7-day limit.

## Optional — Google Photos backup

Photo backup to the Unified Drive needs nothing extra. To back up into **Google Photos**:

1. **APIs & Services → Library → Photos Library API → Enable** (in the same project).
2. **Google Auth Platform → Data access → Add or remove scopes** → add `https://www.googleapis.com/auth/photoslibrary.appendonly` → Save.
3. In Testing mode the account must still be a test user. When the user picks a Google Photos account in CloudMerge, Google asks once for the extra permission (incremental consent); Drive access is unchanged.

The app only asks for the append-only scope: it can add photos but cannot list, read, change or delete anything in Google Photos.

## Publishing (verification)

The full `drive` scope is a **restricted scope**. Testing mode is fine for personal use. To let anyone install it, for example from Google Play:

1. Set the publishing status to **In production**.
2. Submit for **OAuth app verification**: a homepage, a privacy policy URL (you can host [PRIVACY_POLICY.md](PRIVACY_POLICY.md)), authorized domains, and a demo video of every scope in use.
3. Pass a yearly **CASA** (Cloud Application Security Assessment) for restricted scopes, through a Google-approved assessor.
4. On Google Play, also complete the Data safety form. It matches the privacy policy: no data is collected or shared.

CloudMerge does not bypass any of this. Accounts added with *Only CloudMerge's files* use the non-sensitive `drive.file` scope, which needs no assessment, but they can't see files CloudMerge did not create. The full step-by-step, with text you can paste, is in [PUBLISHING.md](PUBLISHING.md).
