#!/usr/bin/env bash
# Run once on your own trusted Linux/WSL machine, not on an ephemeral CI runner.
set -euo pipefail
umask 077
repo=${1:-stdinin/MeloSnow}
dir=${MELOSNOW_SIGNING_DIR:-"$HOME/.config/melosnow/signing"}
for tool in keytool openssl gh base64; do
    command -v "$tool" >/dev/null || { echo "$tool is required" >&2; exit 1; }
done
gh auth status >/dev/null || { echo "Authenticate GitHub CLI first." >&2; exit 1; }
mkdir -p -- "$dir"
chmod 700 "$dir"
store="$dir/melosnow.p12"
passfile="$dir/password"
if [[ ! -e $store && ! -e $passfile ]]; then
    # A new signer cannot update previously installed APKs signed with other keys.
    stage=$(mktemp -d "$dir/.new.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    openssl rand -hex 32 > "$stage/password"
    keytool -genkeypair -keystore "$stage/melosnow.p12" -storetype PKCS12 \
        -storepass:file "$stage/password" -alias melosnow -keyalg RSA -keysize 3072 \
        -validity 10000 -dname 'CN=MeloSnow, O=Personal Development' >/dev/null
    mv -- "$stage/melosnow.p12" "$store"
    mv -- "$stage/password" "$passfile"
elif [[ ! -f $store || ! -f $passfile ]]; then
    echo "Incomplete local signing backup; restore both files, never regenerate automatically." >&2
    exit 1
fi
chmod 600 "$store" "$passfile"
fingerprint=$(keytool -exportcert -keystore "$store" -storetype PKCS12 \
    -storepass:file "$passfile" -alias melosnow | openssl dgst -sha256 | awk '{print $NF}')
[[ $fingerprint =~ ^[0-9a-f]{64}$ ]] || exit 1
# Refuse to update an already pinned repository with a different certificate.
# A missing variable is treated separately from a failed API/authentication request.
variables=$(gh api "repos/$repo/actions/variables" --paginate --jq '.variables[] | select(.name == "MELOSNOW_SIGNER_SHA256") | .value')
if [[ -n $variables && ${variables,,} != "$fingerprint" ]]; then
    echo "Repository signer differs; restore the original key instead." >&2
    exit 1
fi
# Set the pin first so a partly configured workflow fails closed.
gh variable set MELOSNOW_SIGNER_SHA256 --repo "$repo" --body "$fingerprint"
base64 -w0 "$store" | gh secret set MELOSNOW_SIGNING_KEYSTORE_B64 --repo "$repo"
tr -d '\r\n' < "$passfile" | gh secret set MELOSNOW_SIGNING_PASSWORD --repo "$repo"
printf 'Pinned signer: %s\nLocal key and password: %s\nBack up both securely; do not commit or share them.\n' "$fingerprint" "$dir"
