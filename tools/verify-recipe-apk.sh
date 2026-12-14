#!/usr/bin/env bash
# Verify the actual APK from the full CI before retaining a one-off test artifact.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REF:-}" = refs/heads/feature/non-destructive-recipe-20261214
test "$(git rev-parse HEAD)" = "${GITHUB_SHA:?}"
python3 tools/check_security_invariants.py
sdk="$ANDROID_HOME/build-tools/35.0.0"
apk=app/build/outputs/apk/debug/app-debug.apk
config=app/build/generated/source/buildConfig/debug/org/lepotager/resiliencevault/BuildConfig.java
test -s "$apk"
test -s "$config"
python3 - "$config" <<'PY'
import re,sys
s=open(sys.argv[1]).read()
for f in ('PRODUCTION_CRYPTO_READY','PORTABLE_BACKGROUND_READY','SMS_REMOTE_PANIC_READY',
          'SIMPLEX_COOPERATIVE_ERASE_READY','SIMPLEX_BRIDGE_READY','TELEGRAM_NATIVE_READY','TELEGRAM_CONFIGURED'):
    assert re.search(r'boolean\s+'+f+r'\s*=\s*false\s*;',s), f
assert re.search(r'int\s+TELEGRAM_API_ID\s*=\s*0\s*;',s)
assert re.search(r'String\s+TELEGRAM_API_HASH\s*=\s*""\s*;',s)
PY
out="$RUNNER_TEMP/rv-recipe"
mkdir -p "$out"
"$sdk/apksigner" verify --verbose --print-certs "$apk" > "$out/signature.txt"
"$sdk/aapt" dump badging "$apk" > "$out/identity.txt"
"$sdk/aapt" dump permissions "$apk" > "$out/permissions.txt"
"$sdk/aapt" dump xmltree "$apk" AndroidManifest.xml > "$out/manifest.txt"
grep -F "package: name='org.lepotager.resiliencevault.debug'" "$out/identity.txt"
grep -F "application-label:'Resilience Vault - Recette'" "$out/identity.txt"
grep -E 'android:allowBackup.*0x0$' "$out/manifest.txt"
grep -E 'android:usesCleartextTraffic.*0x0$' "$out/manifest.txt"
if grep -E 'android.permission.(INTERNET|MANAGE_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|READ_EXTERNAL_STORAGE|READ_MEDIA_[A-Z_]+|RECEIVE_SMS|READ_SMS|SEND_SMS|SYSTEM_ALERT_WINDOW|REQUEST_DELETE_PACKAGES|REQUEST_INSTALL_PACKAGES)' "$out/permissions.txt"; then
    echo "Unexpected sensitive permission in test APK" >&2
    exit 1
fi
cp "$apk" "$out/Resilience-Vault-0.1.0-recette.apk"
(cd "$out" && sha256sum Resilience-Vault-0.1.0-recette.apk > SHA256SUMS)
printf 'Source SHA: %s\nNon-destructive test build, isolated package, ephemeral debug signature.\nNo production capability, no real backup or deletion, no production keys.\n' "$GITHUB_SHA" > "$out/README.txt"
