#!/usr/bin/env bash
# Finds uses of the APIs Apple wants a declared reason for, and checks them against the privacy manifest.
#
#   scripts/privacy-check.sh                   # the sources
#   scripts/privacy-check.sh app <path>        # a built ClusterNav.app, its extensions and frameworks
#
# Exit 0: every use is declared. Exit 1: a use is not. Exit 2: something needed is missing.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$ROOT/ClusterNav/PrivacyInfo.xcprivacy"
CATEGORIES="UserDefaults SystemBootTime FileTimestamp DiskSpace ActiveKeyboards"
APP_SOURCES="ClusterNav Shared Packages/RideCore/Sources"
EXTENSION_SOURCES="ClusterNavWidgets ClusterNavShare Shared Packages/RideCore/Sources"

# What each category looks like in Swift.
source_pattern() {
  case "$1" in
    UserDefaults) echo '\bUserDefaults\b' ;;
    SystemBootTime) echo '\bsystemUptime\b|\bmach_absolute_time\b' ;;
    FileTimestamp) echo '\.creationDate\b|\.modificationDate\b|\bfileModificationDate\b|\bcontentModificationDate(Key)?\b|\bcreationDateKey\b|\b[fl]?stat(at)?[[:space:]]*\([^)]*&|\bf?getattrlist(bulk|at)?[[:space:]]*\(' ;;
    DiskSpace) echo '\bvolumeAvailableCapacity|\bvolumeTotalCapacity|\bsystemFreeSize\b|\.systemSize\b|\battributesOfFileSystem\b|\bf?statv?fs[[:space:]]*\(' ;;
    ActiveKeyboards) echo '\bactiveInputModes\b' ;;
  esac
}

# What it leaves among the symbols a binary takes from the system. Empty when it leaves none.
symbol_pattern() {
  case "$1" in
    UserDefaults) echo '^_OBJC_CLASS_\$_NSUserDefaults$' ;;
    SystemBootTime) echo '^_mach_absolute_time$' ;;
    FileTimestamp) echo '^_(stat|fstat|lstat|fstatat|getattrlist|getattrlistbulk|fgetattrlist|getattrlistat|NSFileCreationDate|NSFileModificationDate|NSURLContentModificationDateKey|NSURLCreationDateKey)$|URLResourceValuesV23contentModificationDate|URLResourceValuesV12creationDate' ;;
    DiskSpace) echo '^_(statfs|statvfs|fstatfs|fstatvfs|NSURLVolumeAvailableCapacity.*|NSURLVolumeTotalCapacityKey|NSFileSystemFreeSize|NSFileSystemSize)$|volumeAvailableCapacity|volumeTotalCapacity' ;;
    ActiveKeyboards) ;;
  esac
}

# An Objective-C property such as `systemUptime` is not among those symbols, only its name is in the binary.
selector_pattern() {
  case "$1" in
    UserDefaults) ;;
    SystemBootTime) echo '^systemUptime$' ;;
    FileTimestamp) echo '^(creationDate|modificationDate|fileModificationDate)$' ;;
    DiskSpace) echo '^(systemFreeSize|systemSize)$' ;;
    ActiveKeyboards) echo '^activeInputModes$' ;;
  esac
}

need() {
  command -v "$1" > /dev/null || { echo "BLOCKED: $1 missing (xcode-select --install)" >&2; exit 2; }
}

# The categories a manifest declares, one on each line.
declared() {
  plutil -convert json -o - "$1" | /usr/bin/python3 -c '
import json, sys
for entry in json.load(sys.stdin).get("NSPrivacyAccessedAPITypes", []):
    if entry.get("NSPrivacyAccessedAPITypeReasons"):
        print(entry["NSPrivacyAccessedAPIType"].replace("NSPrivacyAccessedAPICategory", ""))'
}

has() { printf '%s\n' "$1" | grep -qx "$2"; }

failed=0
report() {
  echo "$1" >&2
  printf '%s\n' "$2" | sed 's/^/  /' >&2
  failed=1
}

uses_in_sources() {
  local pattern="$1"
  shift
  (cd "$ROOT" && grep -rnE --include='*.swift' "$pattern" "$@") || [[ $? == 1 ]]
}

check_sources() {
  local category pattern uses names
  names="$(declared "$MANIFEST")"
  for category in $CATEGORIES; do
    pattern="$(source_pattern "$category")"
    # The folder lists are meant to be split into words.
    # shellcheck disable=SC2086
    uses="$(uses_in_sources "$pattern" $APP_SOURCES)"
    if [[ -n "$uses" ]] && ! has "$names" "$category"; then
      report "$category is used but not declared in ClusterNav/PrivacyInfo.xcprivacy:" "$uses"
    elif [[ -z "$uses" ]] && has "$names" "$category"; then
      echo "note: $category is declared, and nothing in the sources uses it. A linked binary may."
    fi
    # shellcheck disable=SC2086
    uses="$(uses_in_sources "$pattern" $EXTENSION_SOURCES)"
    [[ -z "$uses" ]] || report "$category is used in an extension, and those carry no privacy manifest:" "$uses"
  done
}

# Fails when a binary uses a category that is not among the declared ones.
check_binary() {
  local binary="$1" names="$2" category pattern symbols selectors found
  # Read before the loop: a tool that fails must stop the check and not look like "no uses".
  symbols="$(nm -u "$binary" | awk '{print $NF}')"
  selectors="$(otool -v -s __TEXT __objc_methname "$binary" | awk 'NR > 2 {print $NF}')"
  for category in $CATEGORIES; do
    found=""
    # An empty pattern would match every line.
    pattern="$(symbol_pattern "$category")"
    [[ -z "$pattern" ]] || found+="$(printf '%s\n' "$symbols" | grep -E "$pattern" || true)"
    pattern="$(selector_pattern "$category")"
    [[ -z "$pattern" ]] || found+="${found:+$'\n'}$(printf '%s\n' "$selectors" | grep -E "$pattern" || true)"
    found="$(printf '%s\n' "$found" | sed '/^$/d' | sort -u)"
    [[ -z "$found" ]] || has "$names" "$category" || report "$category is used but not declared by $(basename "$binary"):" "$found"
  done
}

executable() { echo "$1/$(plutil -extract CFBundleExecutable raw "$1/Info.plist")"; }

check_bundle() {
  local bundle="$1" names="" code
  [[ ! -f "$bundle/PrivacyInfo.xcprivacy" ]] || names="$(declared "$bundle/PrivacyInfo.xcprivacy")"
  check_binary "$(executable "$bundle")" "$names"
  # A debug build keeps its code here and leaves only a stub in the executable.
  for code in "$bundle"/*.debug.dylib; do
    [[ ! -f "$code" ]] || check_binary "$code" "$names"
  done
}

check_app() {
  local app="${1%/}" bundle
  [[ -f "$app/Info.plist" ]] || { echo "BLOCKED: no app at $app" >&2; exit 2; }
  need nm
  need otool
  check_bundle "$app"
  for bundle in "$app"/PlugIns/*.appex "$app"/Frameworks/*.framework; do
    [[ ! -d "$bundle" ]] || check_bundle "$bundle"
  done
}

need plutil
[[ -x /usr/bin/python3 ]] || { echo "BLOCKED: python3 missing (xcode-select --install)" >&2; exit 2; }
case "${1:-source}" in
  source) [[ $# -le 1 ]] || { echo "usage: $0 [source | app <path to ClusterNav.app>]" >&2; exit 64; }; check_sources ;;
  app) [[ $# == 2 ]] || { echo "usage: $0 [source | app <path to ClusterNav.app>]" >&2; exit 64; }; check_app "$2" ;;
  *) echo "usage: $0 [source | app <path to ClusterNav.app>]" >&2; exit 64 ;;
esac
[[ "$failed" == 0 ]] || { echo "PRIVACY CHECK FAILED" >&2; exit 1; }
echo "PRIVACY CHECK PASSED"
