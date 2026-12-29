#!/usr/bin/env bash
# Reproducible test entry point.
#
#   scripts/test.sh core   # RideCore package tests (works with Command Line Tools only)
#   scripts/test.sh app    # iOS app tests on a simulator (needs full Xcode)
#   scripts/test.sh smoke  # one short simulator flow; separates runner failures from app failures
#   scripts/test.sh relay  # the group ride relay (needs Node.js 22 or later)
#   scripts/test.sh hud    # the Open HUD decoder against its golden vectors, and the licence tags (needs cc and python3)
#   scripts/test.sh packs  # the offline pack tools (needs Node.js 22 or later)
#   scripts/test.sh all    # core, hud, packs, relay and app
#
# Env for `app`: SIMULATOR_UDID (default: a running iPhone simulator, or else one with the newest iOS),
#                RESULT_BUNDLE (default: fresh path under the evidence root).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
EVIDENCE="${EVIDENCE_DIR:-$ROOT/.omo/evidence/n250-ios-navigation}"
CLT_FRAMEWORKS=/Library/Developer/CommandLineTools/Library/Developer/Frameworks
CLT_LIBS=/Library/Developer/CommandLineTools/Library/Developer/usr/lib

# Prefer an installed, licence-accepted Xcode without needing `sudo xcode-select`.
XCODE_DEV=/Applications/Xcode.app/Contents/Developer
if [[ -z "${DEVELOPER_DIR:-}" && "$(xcode-select -p)" == *CommandLineTools* ]] \
  && [[ -x "$XCODE_DEV/usr/bin/xcodebuild" ]]; then
  export DEVELOPER_DIR="$XCODE_DEV"
fi

has_xcode() {
  xcodebuild -showsdks > /dev/null 2>&1
}

core() {
  if has_xcode; then
    swift test --package-path "$ROOT/Packages/RideCore"
  else
    # Command Line Tools ship Swift Testing but SwiftPM does not find it on its own,
    # and the default build system cannot initialise without Xcode.
    swift test --package-path "$ROOT/Packages/RideCore" --build-system native \
      -Xswiftc -F"$CLT_FRAMEWORKS" -Xlinker -F"$CLT_FRAMEWORKS" \
      -Xlinker -rpath -Xlinker "$CLT_FRAMEWORKS" -Xlinker -rpath -Xlinker "$CLT_LIBS"
  fi
}

relay() {
  command -v npm > /dev/null || { echo "BLOCKED: npm missing (brew install node)" >&2; exit 2; }
  [[ -d "$ROOT/relay/node_modules" ]] || npm --prefix "$ROOT/relay" ci
  npm --prefix "$ROOT/relay" test
}

packs() {
  command -v node > /dev/null || { echo "BLOCKED: node missing (brew install node)" >&2; exit 2; }
  node --test "$ROOT"/scripts/packs/test/*.test.mjs
}

# Everything in hud/ is under MIT, unlike the app, and says so itself.
hud_licences() {
  local file bad=0
  while IFS= read -r file; do
    case "$file" in
      */LICENSE | *.license) ;;
      *.json) [[ -f "$file.license" ]] || { echo "no licence beside ${file#"$ROOT"/}" >&2; bad=1; } ;;
      *) head -5 "$file" | grep -q "SPDX-License-Identifier: MIT" || { echo "no licence tag in ${file#"$ROOT"/}" >&2; bad=1; } ;;
    esac
  done < <(find "$ROOT/hud" -name .pio -prune -o -type f ! -name .DS_Store -print)
  [[ "$bad" == 0 ]] || return 1
  echo "OPEN HUD LICENCE TAGS OK"
}

hud() {
  "$ROOT/hud/decoder/test.sh"
  cmp -s "$ROOT/hud/vectors/open-hud-v1.json" "$ROOT/Packages/RideCore/Tests/RideCoreTests/Resources/open-hud/open-hud-v1.json" \
    || { echo "Open HUD vectors differ: copy hud/vectors/open-hud-v1.json over the RideCore copy" >&2; return 1; }
  hud_licences
  local uuid file
  for uuid in $(python3 -c 'import json, sys; print(*json.load(open(sys.argv[1]))["uuids"].values())' "$ROOT/hud/vectors/open-hud-v1.json"); do
    for file in hud/SPEC.md hud/decoder/open_hud.h Packages/RideCore/Sources/RideCore/Drivers/OpenHUDDriver.swift; do
      # The app's driver comes after the decoder.
      [[ ! -f "$ROOT/$file" ]] || grep -q "$uuid" "$ROOT/$file" || { echo "$uuid is not in $file" >&2; return 1; }
    done
  done
}

simulator_udid() {
  if [[ -n "${SIMULATOR_UDID:-}" ]]; then
    printf '%s\n' "$SIMULATOR_UDID"
    return
  fi
  local udid
  if ! udid="$(xcrun simctl list devices available -j 2>/dev/null \
    | /usr/bin/python3 -c '
import json, re, sys
found = []
for runtime, group in json.load(sys.stdin)["devices"].items():
    version = re.search(r"iOS-(\d+)-(\d+)", runtime)
    if version and int(version[1]) >= 17:
        found += [(x["state"] == "Booted", int(version[1]), int(version[2]), x["udid"]) for x in group if x["name"].startswith("iPhone")]
print(max(found)[3] if found else "")' 2>/dev/null)" \
    || [[ -z "$udid" ]]; then
    echo "BLOCKED: no available iPhone simulator with iOS 17 or later; select full Xcode and install an iOS simulator runtime." >&2
    return 2
  fi
  printf '%s\n' "$udid"
}

prepare_simulator_project() {
  if ! has_xcode; then
    echo "BLOCKED: full Xcode is not installed/selected (xcode-select -p: $(xcode-select -p))." >&2
    echo "Install Xcode from the App Store, then: sudo xcode-select -s /Applications/Xcode.app" >&2
    exit 2
  fi
  command -v xcodegen > /dev/null || { echo "BLOCKED: xcodegen missing (brew install xcodegen)" >&2; exit 2; }
  (cd "$ROOT" && xcodegen generate --quiet)
}

# A granted location permission makes the map's live position dot animate nonstop, and XCUITest then
# waits ~60 s for the app to go idle before every tap. Only a running simulator can be told to forget it.
reset_location() {
  xcrun simctl bootstatus "$1" -b > /dev/null
  xcrun simctl privacy "$1" reset location > /dev/null 2>&1 || true
}

app() {
  local udid
  udid="$(simulator_udid)" || exit 2
  prepare_simulator_project
  local bundle="${RESULT_BUNDLE:-$EVIDENCE/app-tests-$(date +%Y%m%d-%H%M%S).xcresult}"
  mkdir -p "$(dirname "$bundle")"
  reset_location "$udid"
  echo "simulator: $udid"
  echo "result bundle: $bundle"
  xcodebuild test -project "$ROOT/ClusterNav.xcodeproj" -scheme ClusterNav \
    -destination "platform=iOS Simulator,id=$udid" -resultBundlePath "$bundle"
}

# One short simulator flow on its own. Exit 0: passed. Exit 1: build failed or
# the flow failed after starting. Exit 3: the runner did not reach the flow;
# retried once before it is reported.
smoke() {
  local udid
  udid="$(simulator_udid)" || exit 2
  prepare_simulator_project
  reset_location "$udid"
  local log attempt
  log="$(mktemp -t clusternav-smoke)"
  for attempt in 1 2; do
    if xcodebuild test -project "$ROOT/ClusterNav.xcodeproj" -scheme ClusterNav \
      -destination "platform=iOS Simulator,id=$udid" -parallel-testing-enabled NO \
      -only-testing:ClusterNavUITests/SmokeUITests > "$log" 2>&1; then
      echo "SMOKE PASSED"
      rm -f "$log"
      return 0
    fi
    if grep -q "BUILD FAILED\|\.swift:[0-9]*:[0-9]*: error:" "$log"; then
      echo "SMOKE FAILED: the app did not build" >&2
      grep -E "\.swift:[0-9]+:[0-9]+: error:" "$log" | head -5 >&2 || true
      echo "log: $log" >&2
      return 1
    fi
    # Once the flow starts, a lost connection or missing completion can be the
    # app crashing. Only pre-flow runner failures are safe to retry.
    if grep -Eiq "Test Case '.*SmokeUITests.*' (started|failed|passed)|SmokeUITests\.swift:[0-9]+: error|app(lication)?.{0,100}(crashed|terminated unexpectedly|exited unexpectedly|is not running)" "$log"; then
      echo "SMOKE FAILED: the app flow failed or stopped after starting" >&2
      grep -E "SmokeUITests.swift:[0-9]+: error|Test Case '.*SmokeUITests.*' failed" "$log" >&2 || true
      echo "log: $log" >&2
      return 1
    fi
    if [[ "$attempt" == 1 ]]; then
      echo "smoke attempt $attempt: the test runner did not reach the flow; retrying" >&2
    fi
  done
  echo "SMOKE INCONCLUSIVE: the test runner never reached the flow" >&2
  grep -E "error:|Testing failed|BUILD FAILED" "$log" | head -5 >&2 || true
  echo "log: $log" >&2
  return 3
}

case "${1:-core}" in
  core) core ;;
  app) app ;;
  smoke) smoke ;;
  relay) relay ;;
  hud) hud ;;
  packs) packs ;;
  all) core; hud; packs; relay; app ;;
  *) echo "usage: $0 [core|app|smoke|relay|hud|packs|all]" >&2; exit 64 ;;
esac
