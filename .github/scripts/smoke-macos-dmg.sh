#!/usr/bin/env bash
set -euo pipefail

fail() {
    echo "error: $*" >&2
    exit 1
}

shopt -s nullglob
images=(desktopApp/build/compose/binaries/main/dmg/*.dmg)
(( ${#images[@]} == 1 )) || fail "Expected one macOS DMG, found ${#images[@]}"

work="$(mktemp -d "${TMPDIR:-/tmp}/valroot-macos-smoke.XXXXXX")"
mount="$work/dmg"
mkdir "$mount" "$work/tmp"
mounted=false
app_pid=""
cleanup() {
    if [[ -n "$app_pid" ]]; then
        kill "$app_pid" 2>/dev/null || true
        wait "$app_pid" 2>/dev/null || true
    fi
    if $mounted; then hdiutil detach "$mount" -quiet || true; fi
    rm -rf "$work"
}
trap cleanup EXIT

hdiutil attach -nobrowse -readonly -mountpoint "$mount" "${images[0]}" >/dev/null
mounted=true
[[ -d "$mount/Valroot.app" ]] || fail "DMG does not contain Valroot.app"
cp -R "$mount/Valroot.app" "$work/Valroot.app"

cat > "$work/window.swift" <<'SWIFT'
import CoreGraphics
import Darwin
import Foundation

guard let pid = Int(CommandLine.arguments[1]),
      let windows = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID)
        as? [[String: Any]] else { exit(1) }
let hasWindow = windows.contains { window in
    guard window[kCGWindowOwnerPID as String] as? Int == pid,
          window[kCGWindowLayer as String] as? Int == 0,
          let bounds = window[kCGWindowBounds as String] as? [String: Double] else { return false }
    return (bounds["Width"] ?? 0) > 100 && (bounds["Height"] ?? 0) > 100
}
exit(hasWindow ? 0 : 1)
SWIFT
swiftc "$work/window.swift" -o "$work/window"

JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$work/tmp" \
    "$work/Valroot.app/Contents/MacOS/Valroot" --demo > "$work/app.log" 2>&1 &
app_pid=$!

deadline=$((SECONDS + 120))
while (( SECONDS < deadline )); do
    if ! kill -0 "$app_pid" 2>/dev/null; then
        cat "$work/app.log" >&2
        fail "The packaged app exited during startup"
    fi
    candidates=("$work/tmp"/valroot-demo-*/portfolio.sqlite)
    if (( ${#candidates[@]} == 1 )) &&
        [[ "$(sqlite3 "${candidates[0]}" "SELECT EXISTS(SELECT 1 FROM ledger_activities WHERE id='demo-pending');" 2>/dev/null)" == 1 ]] &&
        "$work/window" "$app_pid"; then
        [[ "$(sqlite3 "${candidates[0]}" 'PRAGMA integrity_check;')" == ok ]] || fail "The app database failed SQLite integrity_check"
        echo "DMG smoke launch passed: SQLite initialized and the Valroot window is visible."
        exit 0
    fi
    sleep 2
done
cat "$work/app.log" >&2
fail "The app did not initialize its isolated database and present its main window"
