# Letting anyone use CloudMerge with their own Gmail

CloudMerge never has a server and never sees passwords: each person signs in on Google's own page
and Google decides who may sign in. Who that is depends on the **publishing status** of the OAuth
consent screen in your Google Cloud project and on the **scopes** the app asks for. No code can
change Google's rules; this page lists what you do in the Console.

## বাংলায় সংক্ষেপে

1. **আজই:** Google Auth Platform → **Audience** → **Publish app**। এরপর যে কেউ নিজের Gmail দিয়ে সাইন ইন করতে পারবে, Test users তালিকায় যোগ করতে হবে না, ৭ দিনে আর লগআউট হবে না।
2. **"শুধু CloudMerge-এর ফাইল" (সীমিত অ্যাক্সেস):** এতে Google কোনো সতর্কবার্তা দেখায় না, ব্যবহারকারীর সংখ্যায় সীমা নেই। অ্যাপ এখন এটিই আগে থেকে বেছে রাখে। অসুবিধা: Drive-এ আগে থেকে থাকা ফাইল দেখা যায় না, শুধু CloudMerge দিয়ে আপলোড করা ফাইল দেখা যায়।
3. **"পুরো Drive":** Google যাচাই (verification) না করা পর্যন্ত "Google hasn't verified this app" পাতা আসবে (*Advanced → Go to CloudMerge* চাপতে হয়), আর পুরো প্রজেক্টে **মোট ১০০ জনের বেশি** এটি দিতে পারবে না। সীমা তুলতে নিচের Verification ধাপ (CASA নিরাপত্তা মূল্যায়নসহ) শেষ করতে হবে।
4. **Google Photos ব্যাকআপ:** এটি *sensitive* scope। যাচাই না হলে এখানেও সতর্কবার্তা আর ১০০ জনের সীমা থাকে, তবে এর জন্য CASA লাগে না।

## The two access levels

| | Whole Drive | Only CloudMerge's files |
|---|---|---|
| Scope | `https://www.googleapis.com/auth/drive` | `https://www.googleapis.com/auth/drive.file` |
| Google's class | Restricted | Non-sensitive |
| Sees files that already exist | Yes | No, only files CloudMerge uploaded or created |
| Unified Drive, upload, photo backup, sync, backups, combined free space | Yes | Yes |
| Copy/move between accounts | Any file | Files CloudMerge created |
| Shared drives | Yes | No (Google refuses the list) |
| Before verification | Warning screen; at most 100 people per project, for the project's whole life | No warning, no limit |
| To remove the limit | Verification **and** a yearly CASA security assessment | Nothing |

People choose the level per account when they add it, and can switch later in
**Accounts → ⋮ → Switch to … access**, which signs in again. Accounts added before 1.2.0 keep whole-Drive access.

The level preselected in the dialog comes from the build: `LIMITED` by default, so that strangers
don't use up the 100-person allowance. Build with `-PdefaultDriveAccess=FULL` (or
`defaultDriveAccess=FULL` in `oauth.properties`) to preselect whole Drive.

`email` and `profile` are non-sensitive. Google Photos upload (`photoslibrary.appendonly`) is
sensitive and is asked for only when someone turns on Google Photos backup.

## Step 1: publish (today, free)

1. [Google Auth Platform](https://console.cloud.google.com/auth/overview) → **Audience** → *Publishing status: Testing* → **Publish app** → Confirm.
2. Users no longer need to be on the test-user list, and their sign-ins no longer expire after 7 days.
3. Until verification, anyone who grants a restricted or sensitive scope sees the "unverified app" screen,
   and Google counts them toward the lifetime cap of 100 users. Limited-access accounts ask only for
   non-sensitive scopes and should not see this screen.

Keep the APK link private until you are ready: anyone with it can use your project's allowance.

## Step 2: verification (removes the 100-person cap for whole Drive and Google Photos)

Google reviews the app. With a restricted scope it also requires an independent security
assessment (CASA), which you renew every year. Sensitive-only review takes days; restricted review takes weeks.

### 2a. Branding (Google Auth Platform → Branding)
- **App name:** CloudMerge. **User support email** and **developer contact**: an address you read.
- **Logo:** 120×120 PNG (Google checks it before showing it).
- **Application home page** and **privacy policy:** public pages on a domain you own. This repository
  already has them in `cloudmerge/site/` (`index.html`, `privacy.html`). Publish them, for example with GitHub
  Pages (Settings → Pages), or on your own domain.
- **Authorized domains:** the domain of those pages. Prove you own it in
  [Google Search Console](https://search.google.com/search-console) with the same Google account.
  The home page must describe the app and link to the privacy policy. The privacy policy must say
  how Google user data is used (the existing one covers Drive, Photos, storage on the phone, Limited Use).

### 2b. Data access: justification text you can paste

**`.../auth/drive`**
> CloudMerge is a file manager that combines the storage of several Google accounts into one view.
> The user browses all files in each Drive and copies or moves existing files between their own
> accounts, for example to free space in a full account. These are files the app did not create, so
> `drive.file` cannot reach them, and the Picker cannot select whole folder trees for moving.
> All transfers run between the user's phone and Google; there is no server, and no data is shared,
> sold or used for ads. Users who don't need this can pick "Only CloudMerge's files" (`drive.file`).

**`.../auth/drive.file`**
> Limited mode: CloudMerge uploads, lists and manages only the files it created (backups, photo backup, sync).

**`.../auth/photoslibrary.appendonly`**
> Optional automatic photo backup: new photos and videos from the phone's gallery are uploaded to
> the user's own Google Photos library. The app only adds items; it cannot read, change or delete
> anything already in Google Photos.

### 2c. Demo video (unlisted YouTube link)
Record one video on a phone:
1. Open CloudMerge → Accounts → Add account → *Whole Drive* → sign in. Show that the Google consent
   screen shows the app name, and that the browser address bar shows your OAuth **client ID**.
2. Show the scopes being used: browse a Drive folder, copy a file to another account, move one.
3. Settings → Photo backup → choose Google Photos → the consent screen for Photos → a photo is uploaded.
4. Show *Only CloudMerge's files* as the alternative.

### 2d. Submit, then the security assessment
1. Google Auth Platform → **Verification Center** → *Prepare for verification* → submit.
2. Answer Google's e-mails. Restricted scopes: when Google says so, book a **CASA Tier 2**
   assessment with an [authorized lab](https://appdefensealliance.dev/casa) (it usually has a fee,
   and you renew it every year). The lab scans the APK and asks questions; the result is a
   *Letter of Validation* that goes to Google.
3. After approval the warning disappears and the cap is lifted.

## Alternatives that need no verification
- **Limited access** (above): no warning, no limit; existing files are not visible.
- **Each person uses their own Google client** for their own accounts: they create a free "Desktop app"
  client in their own Google Cloud project, download its `client_secret_….json`, and open it in
  *Accounts → ⋮ → Own Google client → Open client JSON file*. The step-by-step guide is in the app
  (*How to create one*, English and Bengali). Each account keeps the client it signed in with, so
  accounts from different clients live side by side in one app. This is how rclone-based apps let
  power users avoid shared limits.

  Use this for people's *own* projects. Creating many projects yourself to spread one public app's
  users over them would be a way around Google's per-project limit, which Google's API terms do not
  allow, and Google can suspend every one of those projects at once.

## বাংলায়: তিনটি পথ, তিনটিই অ্যাপে আছে
১. **শুধু CloudMerge-এর ফাইল** অ্যাক্সেস: সীমা নেই, সতর্কবার্তা নেই।
২. **Verification:** পুরো Drive সবার জন্য (উপরের ধাপ)।
৩. **নিজের client:** প্রত্যেকে নিজের Google Cloud প্রজেক্টে "Desktop app" client বানিয়ে `client_secret_….json` ফাইলটি Accounts → ⋮ → *Own Google client* → *Client JSON ফাইল খুলুন* দিয়ে বসায়। অ্যাপের ভেতরে বাংলায় ধাপে ধাপে গাইড আছে।

Sources: [Unverified apps](https://support.google.com/cloud/answer/7454865),
[Manage app audience](https://support.google.com/cloud/answer/15549945),
[OAuth verification FAQ](https://support.google.com/cloud/answer/9110914).
