#!/usr/bin/env bash
# Frostline one-command watch installer (Chromebook Linux / Mac / any Linux)
# Usage:  bash install-frostline.sh            (APK in the same folder)
set -e
cd "$(dirname "$0")"
APK="Frostline-Watch.apk"
B='\033[1;36m'; G='\033[1;32m'; R='\033[1;31m'; N='\033[0m'

echo -e "${B}❄  Frostline watch installer${N}"
[ -f "$APK" ] || { echo -e "${R}Put $APK in this folder first.${N}"; exit 1; }

if ! command -v adb >/dev/null 2>&1; then
  echo "Installing adb (one time only)…"
  if command -v apt-get >/dev/null 2>&1; then sudo apt-get update -qq && sudo apt-get install -y -qq adb
  elif command -v brew >/dev/null 2>&1; then brew install --cask android-platform-tools
  else echo -e "${R}Please install Android platform-tools (adb) first.${N}"; exit 1; fi
fi

while true; do
  echo
  echo -e "${B}On the watch:${N} Settings › Developer options › Wireless debugging › ${B}Pair new device${N}"
  read -rp "  Pairing IP:port shown on the watch (e.g. 192.168.1.23:41235): " PAIR
  read -rp "  6-digit pairing code: " CODE
  adb pair "$PAIR" "$CODE" || { echo -e "${R}Pairing failed – check the numbers and try again.${N}"; continue; }

  echo -e "Now look at the main ${B}Wireless debugging${N} screen (not the pairing pop-up)."
  read -rp "  IP address & Port shown there (e.g. 192.168.1.23:37099): " CONN
  adb connect "$CONN"
  sleep 1
  echo "Installing Frostline…"
  if adb -s "$CONN" install -r "$APK"; then
    echo -e "${G}✓ Frostline installed on this watch!${N}"
    adb -s "$CONN" shell appops set com.frostline.radio REQUEST_INSTALL_PACKAGES allow || true   # updates from the phone app
    adb -s "$CONN" shell am start -n com.frostline.radio/.MainActivity >/dev/null 2>&1 || true
  else
    echo -e "${R}Install failed. If an old 'Blue Radio' or Frostline is on the watch, uninstall it and retry.${N}"
  fi
  adb disconnect "$CONN" >/dev/null 2>&1 || true
  echo
  read -rp "Install on another watch? (y/n): " MORE
  [ "$MORE" = "y" ] || break
done
echo -e "${G}All done. Turn ADB debugging off on the watch to save battery. Have fun out there! 🏂${N}"
