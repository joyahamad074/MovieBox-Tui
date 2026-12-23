#!/usr/bin/env bash
# Creates the permanent signing key for the Android app and stores it as GitHub secrets for
# android-release.yml. Run it ONCE, by the owner of the repository, for example in a GitHub
# Codespace. The key and password stay in ./moviebox-release-key and in the repository's
# secrets; nothing is printed or committed.
#
# Keep a copy of moviebox-release-key somewhere safe: without it no later version can be
# installed over the app.
set -euo pipefail

repo=${1:-$(git config --get remote.origin.url | sed -E 's#(git@|https://)github.com[:/]##; s#\.git$##')}
out=moviebox-release-key
alias=moviebox

for tool in keytool gh openssl base64; do
  command -v "$tool" > /dev/null || { echo "Missing: $tool"; exit 1; }
done
if [ -e "$out" ]; then
  echo "$out already exists. A second key could not update apps signed with the first, so nothing was changed."; exit 1
fi

# A Codespace's own token may not write secrets, so sign in as yourself.
unset GITHUB_TOKEN GH_TOKEN
gh auth status --hostname github.com > /dev/null 2>&1 || gh auth login --hostname github.com --git-protocol https --web --scopes repo
existing=$(gh secret list --repo "$repo" --json name --jq '.[].name')
if grep -qx ANDROID_KEYSTORE_BASE64 <<< "$existing"; then
  echo "$repo already has a signing key. Nothing was changed."; exit 1
fi

umask 077
mkdir "$out"
echo '*' > "$out/.gitignore"
KEY_PASS=$(openssl rand -hex 24)
export KEY_PASS
keytool -genkeypair -keystore "$out/moviebox-android-release.jks" -storetype PKCS12 \
  -alias "$alias" -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=MovieBox-Tui Android" \
  -storepass:env KEY_PASS -keypass:env KEY_PASS
printf 'Key file: moviebox-android-release.jks\nAlias: %s\nPassword: %s\n' "$alias" "$KEY_PASS" > "$out/password.txt"
fingerprint=$(keytool -list -v -keystore "$out/moviebox-android-release.jks" -storepass:env KEY_PASS |
  sed -n 's/^[[:space:]]*SHA256: //p' | head -n 1 | tr -d ':' | tr 'A-F' 'a-f')
[[ "$fingerprint" =~ ^[0-9a-f]{64}$ ]] || { echo "Could not read the key's fingerprint."; exit 1; }

gh variable set ANDROID_SIGNING_CERT_SHA256 --repo "$repo" --body "$fingerprint"
printf '%s' "$KEY_PASS" | gh secret set ANDROID_KEYSTORE_PASSWORD --repo "$repo"
printf '%s' "$KEY_PASS" | gh secret set ANDROID_KEY_PASSWORD --repo "$repo"
printf '%s' "$alias" | gh secret set ANDROID_KEY_ALIAS --repo "$repo"
base64 < "$out/moviebox-android-release.jks" | tr -d '\n' | gh secret set ANDROID_KEYSTORE_BASE64 --repo "$repo"

echo
echo "Done. Download the folder $out and keep it somewhere safe and private."
echo "Never share it or add it to the repository."
