#!/bin/bash
# Creates the release key once: private key only in the Mac keychain and as Actions secret, certificate in the repository.
# The key never touches a file, a log or a command line. An existing key is never replaced: installed apps only accept
# updates signed with the same one.
set -euo pipefail
cd "$(dirname "$0")/.."
item=ekg-karoo-release-key
cert=tools/release-cert.pem
if security find-generic-password -s "$item" >/dev/null 2>&1; then echo "The keychain already has $item, nothing done." >&2; exit 1; fi
if [ -e "$cert" ]; then echo "$cert already exists, nothing done." >&2; exit 1; fi

key=$(openssl ecparam -name prime256v1 -genkey -noout | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\n')
# printf and the redirections are shell built-ins, so the key does not show up in the process list
openssl req -new -x509 -sha256 -days 10950 -subj "/CN=EKG Karoo" -out "$cert" \
  -key <(printf %s "$key" | base64 -d | openssl pkey -inform DER)
printf 'add-generic-password -a ekg-karoo -s %s -l "EKG Karoo release key" -w %s\n' "$item" "$key" | security -i >/dev/null
[ "$(security find-generic-password -s "$item" -w)" = "$key" ] || { echo "The keychain did not store the key." >&2; rm -f "$cert"; exit 1; }
printf %s "$key" | gh secret set EKG_SIGNING_KEY
unset key
openssl x509 -in "$cert" -noout -subject -enddate -fingerprint -sha256
