#!/usr/bin/env bash
# Builds Valroot's macOS installer, an unsigned DMG, on a Mac with Apple silicon running macOS 26 or later.
#
# Usage, from a copy of the repository:
#   scripts/build-macos-dmg.sh           build the DMG
#   scripts/build-macos-dmg.sh --test    run the core and desktop tests first (they include a real keychain test)
#
# Needs JDK 25; when it is missing and Homebrew is installed, the script offers to install Temurin 25. No Android SDK or
# Xcode is needed. The DMG is not signed or notarized: a DMG built on this Mac opens without a warning here, but a copy
# sent to another Mac must be allowed in System Settings › Privacy & Security › Open Anyway.
set -euo pipefail

fail() {
    echo "error: $*" >&2
    exit 1
}

cd "$(dirname "$0")/.."
[[ -f ./gradlew ]] || fail "Run this from a copy of the Valroot repository (gradlew not found)."
# An unzipped copy can lose the executable bit.
chmod +x ./gradlew
[[ "$(uname -s)" == "Darwin" ]] || fail "This script builds the macOS installer; run it on a Mac."
[[ "$(uname -m)" == "arm64" ]] || fail "Valroot needs a Mac with Apple silicon (M1 or later); Intel Macs are not supported."
macos="$(sw_vers -productVersion)"
(( ${macos%%.*} >= 26 )) || fail "Valroot needs macOS 26 or later; this Mac runs macOS $macos. Update macOS in System Settings › General › Software Update."

run_tests=false
for argument in "$@"; do
    case "$argument" in
        --test) run_tests=true ;;
        *) fail "Unknown option $argument (use --test or nothing)." ;;
    esac
done

# JDK 25: the build compiles for Java 25 and bundles its runtime into the app.
if ! java_home="$(/usr/libexec/java_home -v 25 2>/dev/null)"; then
    if command -v brew >/dev/null 2>&1; then
        read -r -p "JDK 25 is not installed. Install Temurin 25 with Homebrew now? [y/N] " answer
        [[ "$answer" == [yY]* ]] || fail "JDK 25 is required. Install it, then run this script again."
        brew install --cask temurin@25
        java_home="$(/usr/libexec/java_home -v 25)" || fail "JDK 25 is still not found after installing it."
    else
        fail "JDK 25 is required. Install the macOS aarch64 .pkg of Temurin 25 from https://adoptium.net/temurin/releases/?version=25 and run this script again."
    fi
fi
export JAVA_HOME="$java_home"
echo "Using JDK: $JAVA_HOME"
command -v hdiutil >/dev/null 2>&1 || fail "hdiutil (part of macOS) is missing."

if $run_tests; then
    echo "Running tests (several minutes; macOS may ask to allow keychain access)…"
    ./gradlew --console=plain :core:jvmTest :desktopApp:test
fi

echo "Building the DMG (the first build downloads dependencies and takes several minutes)…"
./gradlew --console=plain :desktopApp:packageDmg

dmg="$(find desktopApp/build/compose/binaries/main/dmg -name '*.dmg' | head -n 1)"
[[ -n "$dmg" ]] || fail "The build finished but no DMG was found."
echo
echo "DMG: $(cd "$(dirname "$dmg")" && pwd)/$(basename "$dmg")"
echo "SHA-256: $(shasum -a 256 "$dmg" | cut -d' ' -f1)"
echo "Open it, drag Valroot to Applications, then start Valroot from Applications."
echo "To see errors while testing, start it from Terminal: /Applications/Valroot.app/Contents/MacOS/Valroot"
