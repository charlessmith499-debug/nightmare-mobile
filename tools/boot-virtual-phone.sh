#!/usr/bin/env bash
# Standalone diagnostic: no APK build, no physical device access.
set -euo pipefail
avd=${1:?Usage: boot-virtual-phone.sh AVD [existing.apk]}
apk=${2:-}
out=${BOOT_LOG_DIR:-virtual-phone-logs}
mkdir -p "$out"
serial=emulator-5580
adb start-server
if adb devices | grep -q "^$serial[[:space:]]"; then
  echo "Refusing to reuse occupied emulator port" >&2; exit 1
fi
emulator -accel-check >"$out/acceleration.log" 2>&1
emulator -avd "$avd" -port 5580 -accel on -no-window -no-snapshot -no-audio -no-boot-anim -gpu swiftshader_indirect -verbose >"$out/emulator.log" 2>&1 &
pid=$!
cleanup() {
  timeout 20 adb -s "$serial" logcat -d >"$out/logcat.txt" 2>&1 || true
  timeout 20 adb -s "$serial" shell getprop >"$out/properties.txt" 2>&1 || true
  kill "$pid" 2>/dev/null || true
}
trap cleanup EXIT
deadline=$((SECONDS + 600))
while (( SECONDS < deadline )); do
  kill -0 "$pid" || { echo "Emulator exited before boot"; tail -n 100 "$out/emulator.log"; exit 1; }
  boot=$(timeout 10 adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
  if [[ "$boot" == 1 ]] && timeout 10 adb -s "$serial" shell pm path android | grep -q '^package:'; then
    echo "Android boot and package manager ready"
    abi=$(adb -s "$serial" shell getprop ro.product.cpu.abilist | tr -d "\r")
    bridge=$(adb -s "$serial" shell getprop ro.dalvik.vm.native.bridge | tr -d "\r")
    printf "ABI=%s\nNative bridge=%s\n" "$abi" "$bridge" | tee "$out/abi.log"
    if [[ -n "$apk" ]]; then
      [[ ",$abi," == *,arm64-v8a,* ]] || { echo "ARM64 not supported"; exit 1; }
      test -s "$apk"
      sha256sum "$apk" | tee "$out/apk.sha256"
      timeout 180 adb -s "$serial" install -r "$apk" | tee "$out/install.log"
      grep -qx Success "$out/install.log"
    fi
    exit 0
  fi
  sleep 5
done
tail -n 100 "$out/emulator.log"
echo "Android boot timed out; inspect diagnostic logs" >&2
exit 1
