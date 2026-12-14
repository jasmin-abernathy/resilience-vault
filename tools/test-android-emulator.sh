#!/usr/bin/env bash
# Must run only in an ephemeral GitHub-hosted runner. No attached real devices.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test -c /dev/kvm
if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
  sudo chown "$(id -u):$(id -g)" /dev/kvm
fi
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
AVDMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager"
IMAGE='system-images;android-35;default;x86_64'
"$SDKMANAGER" --install 'emulator' 'platform-tools' "$IMAGE"
export ANDROID_AVD_HOME="$(mktemp -d "$RUNNER_TEMP/rv-avd-XXXXXX")"
ADB="$ANDROID_HOME/platform-tools/adb"
EMU="$ANDROID_HOME/emulator/emulator"
# Verify there are no attached devices, then boot only our named fresh AVD.
"$ADB" start-server
[[ -z "$("$ADB" devices | tail -n +2 | tr -d '[:space:]')" ]]
echo no | "$AVDMANAGER" create avd --name rv-ci --package "$IMAGE" --force
"$EMU" -avd rv-ci -port 5554 -no-window -no-audio -no-snapshot -no-boot-anim -gpu software -accel on >"$RUNNER_TEMP/rv-emulator.log" 2>&1 &
EMU_PID=$!
export ANDROID_SERIAL=emulator-5554
cleanup() {
  "$ADB" -s "$ANDROID_SERIAL" emu kill >/dev/null 2>&1 || true
  kill "$EMU_PID" 2>/dev/null || true
  rm -rf -- "$ANDROID_AVD_HOME"
}
trap cleanup EXIT
if ! timeout 180 "$ADB" -s "$ANDROID_SERIAL" wait-for-device; then
  tail -80 "$RUNNER_TEMP/rv-emulator.log"
  exit 1
fi
booted=false
for i in $(seq 1 90); do
  if [[ "$("$ADB" -s "$ANDROID_SERIAL" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then
    booted=true
    break
  fi
  sleep 2
done
if [[ "$booted" != true ]]; then
  tail -80 "$RUNNER_TEMP/rv-emulator.log"
  exit 1
fi
[[ "$("$ADB" -s "$ANDROID_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
"$ADB" -s "$ANDROID_SERIAL" shell input keyevent 82
REPORTS="$RUNNER_TEMP/rv-test-reports"
mkdir -p "$REPORTS"
capture_reports() {
  local destination="$REPORTS/$1"
  mkdir -p "$destination"
  if [[ -d app/build/outputs/androidTest-results/connected ]]; then
    cp -a app/build/outputs/androidTest-results/connected "$destination/xml"
  fi
  if [[ -d app/build/reports/androidTests/connected ]]; then
    cp -a app/build/reports/androidTests/connected "$destination/html"
  fi
}
if ! ./gradlew --no-daemon --stacktrace connectedDebugAndroidTest; then
  capture_reports insecure
  exit 1
fi
capture_reports insecure

# Second pass exercises the otherwise skipped secure-lock test; this PIN is
# fixture-only, on our newly created hosted emulator, never a physical device.
"$ADB" -s "$ANDROID_SERIAL" shell locksettings set-pin 123456
"$ADB" -s "$ANDROID_SERIAL" shell input keyevent 82
if ! ./gradlew --no-daemon --stacktrace connectedDebugAndroidTest \
  '-Pandroid.testInstrumentationRunnerArguments.class=org.lepotager.resiliencevault.crypto.AndroidVaultKekInstrumentedTest#secureDeviceCreatesNonExportableKekAndDeletionIsFinal'; then
  capture_reports secure
  exit 1
fi
capture_reports secure
python3 - "$REPORTS/secure/xml" <<'PYTEST'
import pathlib, sys, xml.etree.ElementTree as ET

name = "secureDeviceCreatesNonExportableKekAndDeletionIsFinal"
tests = [
    t for p in pathlib.Path(sys.argv[1]).rglob("TEST-*.xml")
    for t in ET.parse(p).getroot().iter("testcase")
    if t.get("name") == name
    and t.get("classname", "").endswith(".AndroidVaultKekInstrumentedTest")
]
if not tests or any(t.find(tag) is not None for t in tests for tag in ("skipped", "failure", "error")):
    raise SystemExit("The secure-lock KEK test did not execute successfully")
print("Secure-lock KEK test executed successfully.")
PYTEST
