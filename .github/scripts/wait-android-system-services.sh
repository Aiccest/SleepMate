#!/usr/bin/env bash
set -euo pipefail

# sys.boot_completed can become 1 before Android's package manager,
# activity manager, and Settings provider are ready for APK installation.
attempt=0
until adb shell service check package | grep -q found \
  && adb shell service check activity | grep -q found \
  && adb shell settings get global device_provisioned >/dev/null 2>&1; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 150 ]; then
    echo "::error::Android system services/providers did not become ready within 5 minutes"
    adb shell getprop sys.boot_completed || true
    adb shell service check package || true
    adb shell service check activity || true
    exit 1
  fi
  sleep 2
done

echo "Android package/activity services and Settings provider are ready."
