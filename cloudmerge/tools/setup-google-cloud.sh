#!/usr/bin/env bash
# Creates (or reuses) a Google Cloud project for CloudMerge and enables the Drive API.
# The remaining OAuth steps have no public CLI/API; this script prints exactly what to enter.
# Usage: tools/setup-google-cloud.sh [existing-project-id]
set -euo pipefail

PACKAGE="com.moni.cloudmerge"
SHA1="56:C7:34:5C:82:2A:9D:7C:48:EB:B9:FE:80:63:C7:C1:B4:DB:61:AA"

command -v gcloud >/dev/null || { echo "Install the gcloud CLI first: https://cloud.google.com/sdk/docs/install" >&2; exit 1; }

if ! gcloud auth list --filter=status:ACTIVE --format="value(account)" | grep -q .; then
  echo "Signing in to Google Cloud..."
  gcloud auth login
fi

PROJECT="${1:-}"
if [[ -z "$PROJECT" ]]; then
  PROJECT="cloudmerge-$(LC_ALL=C tr -dc 'a-z0-9' </dev/urandom | head -c 6)"
  read -r -p "Create new Google Cloud project '$PROJECT'? [y/N] " ok
  [[ "$ok" =~ ^[Yy]$ ]] || { echo "Aborted."; exit 1; }
  gcloud projects create "$PROJECT" --name="CloudMerge"
else
  gcloud projects describe "$PROJECT" >/dev/null
fi

echo "Enabling the Google Drive API in $PROJECT..."
gcloud services enable drive.googleapis.com --project="$PROJECT"

cat <<MSG

Done: project $PROJECT exists and the Drive API is enabled.

Finish in the browser (Google provides no CLI for these steps):
  https://console.cloud.google.com/auth/overview?project=$PROJECT

  1. Branding     app name "CloudMerge", support + developer e-mail
  2. Audience     External, status Testing, add every account as a Test user
  3. Data access  add scopes .../auth/drive, .../auth/userinfo.email, .../auth/userinfo.profile
  4. Clients      Create client -> Android
                    Package name: $PACKAGE
                    SHA-1:        $SHA1   (prebuilt APK / debug builds)

Then open CloudMerge -> Accounts -> Add Google account.
MSG
