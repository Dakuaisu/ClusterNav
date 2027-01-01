#!/usr/bin/env bash
# Builds the app the way the App Store gets it, and checks the result.
#
#   scripts/release.sh check      # an unsigned Release archive: layout, versions, privacy, sizes
#   scripts/release.sh links      # the pages the app and the listing name: written down, finished, online
#   scripts/release.sh archive    # the signed archive (needs a paid team)
#   scripts/release.sh export     # the .ipa from it
#   scripts/release.sh validate   # Apple's checks, without uploading
#   scripts/release.sh upload     # to App Store Connect
#   scripts/release.sh all        # one after the other
#
# Env: BUILD_NUMBER   (higher than the last upload of this version; default: the date and time in UTC,
#                      for `check` the one in project.yml)
#      N250_BUNDLE_ID, N250_DEVELOPMENT_TEAM (default: those of Config/Local.xcconfig)
#      ASC_KEY_ID, ASC_ISSUER_ID, ASC_KEY_PATH (an App Store Connect API key; default: the account in Xcode)
#      ASC_USERNAME, ASC_PASSWORD_ITEM (an Apple Account, and the keychain item with its app password)
#      LINKS_OFFLINE=1 (look only at the files, not at the web)
#      ALLOW_DIRTY=1  (archive a changed tree, to practise)
#      DRY_RUN=1      (print the commands instead of running them)
#      EXTRA_SETTINGS (more build settings, separated by spaces)
#      RELEASE_DIR    (default: build/release)
#
# Exit 0: passed. Exit 1: the build or a check failed. Exit 2: something needed is missing. Exit 64: wrong usage.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PURPOSES="NSBluetoothAlwaysUsageDescription NSLocationWhenInUseUsageDescription NSLocationAlwaysAndWhenInUseUsageDescription"
OUT="${RELEASE_DIR:-$ROOT/build/release}"
[[ "$OUT" == /* ]] || OUT="$PWD/$OUT"

# Prefer an installed, licence-accepted Xcode without needing `sudo xcode-select`.
XCODE_DEV=/Applications/Xcode.app/Contents/Developer
if [[ -z "${DEVELOPER_DIR:-}" && "$(xcode-select -p)" == *CommandLineTools* ]] \
  && [[ -x "$XCODE_DEV/usr/bin/xcodebuild" ]]; then
  export DEVELOPER_DIR="$XCODE_DEV"
fi

fail() { echo "RELEASE CHECK FAILED: $1" >&2; exit 1; }

expect() {
  [[ "$2" == "$3" ]] || fail "$1 is '$2', expected '$3'"
}

blocked() { echo "BLOCKED: $1" >&2; exit 2; }

# Runs a command, or only prints it.
run() {
  if [[ "${DRY_RUN:-}" == 1 ]]; then echo "+ $*"; else "$@"; fi
}

value() { plutil -extract "$2" raw "$1/Info.plist" 2> /dev/null || true; }
list() { plutil -extract "$2" json -o - "$1/Info.plist" 2> /dev/null || true; }
bytes() { stat -f%z "$1"; }

prepare() {
  xcodebuild -showsdks > /dev/null 2>&1 || {
    echo "BLOCKED: full Xcode is not installed/selected (xcode-select -p: $(xcode-select -p))." >&2; exit 2; }
  command -v xcodegen > /dev/null || { echo "BLOCKED: xcodegen missing (brew install xcodegen)" >&2; exit 2; }
  (cd "$ROOT" && xcodegen generate --quiet)
  local changed
  changed="$(cd "$ROOT" && git status --porcelain --untracked-files=no -- '*.plist' '*.entitlements')"
  [[ -z "$changed" ]] || fail "the generated files are not those of project.yml:"$'\n'"$changed"
}

archive() {
  local archive="$1" log="$2" settings=()
  [[ -z "${BUILD_NUMBER:-}" ]] || settings+=("CURRENT_PROJECT_VERSION=$BUILD_NUMBER")
  # Meant to be split into words.
  # shellcheck disable=SC2206
  [[ -z "${EXTRA_SETTINGS:-}" ]] || settings+=($EXTRA_SETTINGS)
  # An archive left by an earlier run must not pass for this one's.
  rm -rf "$archive"
  echo "building (log: $log)"
  xcodebuild archive -project "$ROOT/ClusterNav.xcodeproj" -scheme ClusterNav -configuration Release \
    -destination 'generic/platform=iOS' -derivedDataPath "$OUT/DerivedData" -archivePath "$archive" \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" DEVELOPMENT_TEAM="" \
    ${settings[@]+"${settings[@]}"} > "$log" 2>&1 || {
      grep -E "error:|Stack dump:|ARCHIVE FAILED" "$log" | head -10 >&2 || true
      fail "the archive did not build, see $log"
    }
}

check_layout() {
  local archive="$1" app="$2" name
  expect "what the archive installs" "$(cd "$archive/Products" && find . -mindepth 2 -maxdepth 2)" "./Applications/ClusterNav.app"
  expect "the list of extensions" "$(ls "$app/PlugIns" | sort | xargs)" "ClusterNavShare.appex ClusterNavWidgets.appex"
  expect "the list of frameworks" "$(ls "$app/Frameworks" | xargs)" "MapLibre.framework"
  for name in PrivacyInfo.xcprivacy Assets.car LICENSE.md THIRD_PARTY_NOTICES.md OFFLINE_NOTICES.md Frameworks/MapLibre.framework/PrivacyInfo.xcprivacy; do
    [[ -f "$app/$name" ]] || fail "$name is not in the app"
  done
  [[ -z "$(find "$app" -name '*.debug.dylib')" ]] || fail "the app holds a debug library"
  expect "the list of dSYMs" "$(ls "$archive/dSYMs" | sort | xargs)" \
    "ClusterNav.app.dSYM ClusterNavShare.appex.dSYM ClusterNavWidgets.appex.dSYM MapLibre_ios_device.framework.dSYM"
}

check_info() {
  local app="$1" version build bundle key
  expect ITSAppUsesNonExemptEncryption "$(value "$app" ITSAppUsesNonExemptEncryption)" false
  expect UIDeviceFamily "$(list "$app" UIDeviceFamily)" "[1]"
  expect MinimumOSVersion "$(value "$app" MinimumOSVersion)" 17.0
  expect "the icon's name" "$(value "$app" CFBundleIcons.CFBundlePrimaryIcon.CFBundleIconName)" AppIcon
  expect UIBackgroundModes "$(list "$app" UIBackgroundModes)" '["bluetooth-central","bluetooth-peripheral","location","audio"]'
  for key in $PURPOSES; do
    [[ -n "$(value "$app" "$key")" ]] || fail "$key is missing or empty"
  done
  version="$(value "$app" CFBundleShortVersionString)"
  build="$(value "$app" CFBundleVersion)"
  [[ -z "${BUILD_NUMBER:-}" ]] || expect "the build number" "$build" "$BUILD_NUMBER"
  for bundle in "$app" "$app"/PlugIns/*.appex; do
    expect "the version of $(basename "$bundle")" \
      "$(value "$bundle" CFBundleShortVersionString) ($(value "$bundle" CFBundleVersion))" "$version ($build)"
    echo "$(basename "$bundle"): $version ($build)"
  done
}

# Anything else needs a paid membership, or breaks the build of everybody who has none.
check_entitlements() {
  local file
  for file in ClusterNav/ClusterNav.entitlements ClusterNavWidgets/ClusterNavWidgets.entitlements ClusterNavShare/ClusterNavShare.entitlements; do
    [[ -f "$ROOT/$file" ]] || fail "$file is missing"
    plutil -convert json -o - "$ROOT/$file" | /usr/bin/python3 -c '
import json, sys
group, found = "com.apple.security.application-groups", json.load(sys.stdin)
for key in found:
    if key != group:
        sys.exit(f"RELEASE CHECK FAILED: {sys.argv[1]} holds {key}, which is not in the default set (CONTRIBUTING.md)")
if found.get(group) != ["group.$(N250_BUNDLE_ID)"]:
    sys.exit(f"RELEASE CHECK FAILED: {sys.argv[1]}: {group} is {found.get(group)}")' "$file"
  done
}

# The reviewer looks for these words on the screen, so they have to be there.
check_notes() {
  local notes text size
  notes="$(awk '/^```/{f = !f; next} f' "$ROOT/docs/app-review-notes.md")"
  size="$(printf '%s\n' "$notes" | wc -c | xargs)"
  echo "review notes: $size bytes"
  [[ "$size" -le 4000 ]] || fail "App Store Connect takes 4,000 bytes of review notes"
  [[ "$notes" != *"[OWNER:"* ]] || echo "note: the link to the video is still missing from the review notes"
  while IFS= read -r text; do
    [[ "$notes" == *"$text"* ]] || fail "the review notes don't name '$text'"
    (cd "$ROOT" && grep -rqF -- "$text" ClusterNav ClusterNavWidgets Shared Packages/RideCore/Sources) \
      || fail "the review notes name '$text', which is not in the app"
  done <<'TEXTS'
No bike
Bike not connected - follow the phone.
Disconnected
Pre-Ride Ready
Scan for bike
Guidance unavailable
Save with the phone locked too
Simulation mode
Advanced and diagnostics
Coordinates
Use this destination
Get routes
End ride
TEXTS
}

report() {
  local app="$1" bundle
  echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"
  echo "commit: $(git -C "$ROOT" rev-parse --short HEAD)"
  xcodebuild -version | paste -sd' ' -
  echo "extra settings: ${EXTRA_SETTINGS:-none}"
  echo "app: $(du -sk "$app" | cut -f1) KB"
  for bundle in "$app" "$app"/PlugIns/*.appex; do
    echo "$(basename "$bundle") executable: $(bytes "$bundle/$(value "$bundle" CFBundleExecutable)") bytes"
  done
  echo "Assets.car: $(bytes "$app/Assets.car") bytes"
}

# A number that is wrong only shows when Apple refuses the upload, so it is looked at first. The default is the time:
# this history has been rewritten, and a count of commits can fall.
number_build() {
  BUILD_NUMBER="${BUILD_NUMBER:-$(date -u +%Y%m%d%H%M)}"
  [[ "$BUILD_NUMBER" =~ ^[0-9]+(\.[0-9]+){0,2}$ && ${#BUILD_NUMBER} -le 18 ]] || {
    echo "BUILD_NUMBER must be one to three numbers with dots between, at most 18 characters: $BUILD_NUMBER" >&2; exit 64; }
}

has_key() { [[ -n "${ASC_KEY_ID:-}" && -n "${ASC_ISSUER_ID:-}" && -n "${ASC_KEY_PATH:-}" ]]; }

# How xcodebuild signs in, one word on each line. Nothing means the account in Xcode.
build_login() {
  ! has_key || printf '%s\n' -authenticationKeyPath "$ASC_KEY_PATH" -authenticationKeyID "$ASC_KEY_ID" -authenticationKeyIssuerID "$ASC_ISSUER_ID"
}

upload_login() {
  if has_key; then
    printf '%s\n' --api-key "$ASC_KEY_ID" --api-issuer "$ASC_ISSUER_ID" --p8-file-path "$ASC_KEY_PATH"
  elif [[ -n "${ASC_USERNAME:-}" && -n "${ASC_PASSWORD_ITEM:-}" ]]; then
    printf '%s\n' -u "$ASC_USERNAME" -p "@keychain:$ASC_PASSWORD_ITEM"
  else
    echo "The .ipa in $OUT/export can also be dragged into Apple's Transporter app." >&2
    blocked "no way to sign in. Set ASC_KEY_ID, ASC_ISSUER_ID and ASC_KEY_PATH, or ASC_USERNAME and ASC_PASSWORD_ITEM."
  fi
}

# Fills `words` with what a command printed, one word on each line. bash 3.2 has no mapfile.
words_of() {
  words=()
  local line text
  text="$("$@")" || exit $?
  while IFS= read -r line; do [[ -z "$line" ]] || words+=("$line"); done <<< "$text"
}

clean_tree() { [[ -z "$(git -C "$ROOT" status --porcelain)" ]]; }

# The team and the bundle ID are private: whether there is one is said, never which.
check_identity() {
  local settings
  settings="$(xcodebuild -showBuildSettings -project "$ROOT/ClusterNav.xcodeproj" -target ClusterNav -configuration Release \
    ${identity[@]+"${identity[@]}"} 2> /dev/null)"
  grep -qE '^ *DEVELOPMENT_TEAM = .' <<< "$settings" \
    || blocked "no development team. Set N250_DEVELOPMENT_TEAM in Config/Local.xcconfig or the environment."
  ! grep -qE '^ *PRODUCT_BUNDLE_IDENTIFIER = com\.n250ride\.app$' <<< "$settings" \
    || echo "note: the bundle ID is the one in the repository, com.n250ride.app. The App Store needs one of your own."
}

# Apple opens the privacy policy and the support page during review.
links() {
  local bad=0 addresses address name file served status
  addresses="$(grep -ohE 'https://[^"]+' "$ROOT/ClusterNav/App/WebPages.swift")"
  [[ "$(wc -l <<< "$addresses" | xargs)" == 2 ]] || fail "expected two addresses in ClusterNav/App/WebPages.swift"
  served="$(mktemp -t clusternav-page)"
  while IFS= read -r address; do
    file="docs/${address##*/}"
    case "$file" in *privacy*) name="privacy policy" ;; *) name="support page" ;; esac
    grep -qF "$address" "$ROOT/docs/app-store/README.md" || { echo "$name: $address is not in docs/app-store/README.md" >&2; bad=1; }
    if [[ ! -f "$ROOT/$file" ]]; then echo "$name: $file does not exist" >&2; bad=1; continue; fi
    ! grep -qF '[SUPPORT EMAIL]' "$ROOT/$file" || { echo "$name: $file still says [SUPPORT EMAIL]" >&2; bad=1; }
    [[ "${LINKS_OFFLINE:-}" != 1 ]] || continue
    status="$(curl -sSL --max-time 20 -o "$served" -w '%{http_code}' "$address" || true)"
    if [[ "$status" != 200 ]]; then
      echo "$name: HTTP $status. GitHub Pages is not serving docs/ yet (docs/release.md)." >&2; bad=1
    elif ! cmp -s "$served" "$ROOT/$file"; then
      echo "$name: the page served differs from $file. Push, or wait for Pages." >&2; bad=1
    fi
  done <<< "$addresses"
  rm -f "$served"
  [[ "$bad" == 0 ]] || { echo "LINKS FAILED" >&2; exit 1; }
  echo "LINKS PASSED${LINKS_OFFLINE:+ (offline)}"
}

signed_archive() {
  local archive="$OUT/ClusterNav.xcarchive" identity=() words
  number_build
  # Each target makes its own bundle ID, App Group and version from these. PRODUCT_BUNDLE_IDENTIFIER here would give
  # all three the same one.
  [[ -z "${N250_BUNDLE_ID:-}" ]] || identity+=("N250_BUNDLE_ID=$N250_BUNDLE_ID")
  [[ -z "${N250_DEVELOPMENT_TEAM:-}" ]] || identity+=("N250_DEVELOPMENT_TEAM=$N250_DEVELOPMENT_TEAM")
  if [[ "${DRY_RUN:-}" != 1 ]]; then
    [[ "${ALLOW_DIRTY:-}" == 1 ]] || clean_tree || fail "the tree has changes that are not committed (ALLOW_DIRTY=1 to practise)"
    prepare
    [[ "${ALLOW_DIRTY:-}" == 1 ]] || clean_tree || fail "xcodegen changed files that are committed"
    check_identity
    mkdir -p "$OUT"
    rm -rf "$archive"
  fi
  words_of build_login
  run xcodebuild archive -project "$ROOT/ClusterNav.xcodeproj" -scheme ClusterNav -configuration Release \
    -destination 'generic/platform=iOS' -derivedDataPath "$OUT/DerivedData" -archivePath "$archive" \
    -allowProvisioningUpdates ${words[@]+"${words[@]}"} "CURRENT_PROJECT_VERSION=$BUILD_NUMBER" ${identity[@]+"${identity[@]}"}
  [[ "${DRY_RUN:-}" != 1 ]] || return 0
  check_layout "$archive" "$archive/Products/Applications/ClusterNav.app"
  check_info "$archive/Products/Applications/ClusterNav.app"
  "$ROOT/scripts/privacy-check.sh" app "$archive/Products/Applications/ClusterNav.app"
}

export_ipa() {
  local archive="$OUT/ClusterNav.xcarchive" words
  [[ "${DRY_RUN:-}" == 1 || -d "$archive" ]] || blocked "no archive at $archive. Run: $0 archive"
  words_of build_login
  [[ "${DRY_RUN:-}" == 1 ]] || rm -rf "$OUT/export"
  run xcodebuild -exportArchive -archivePath "$archive" -exportOptionsPlist "$ROOT/Config/ExportOptions.plist" \
    -exportPath "$OUT/export" -allowProvisioningUpdates ${words[@]+"${words[@]}"}
}

ipa() {
  if [[ "${DRY_RUN:-}" == 1 ]]; then echo "$OUT/export/ClusterNav.ipa"; return; fi
  local found=("$OUT"/export/*.ipa)
  [[ ${#found[@]} == 1 && -f "${found[0]}" ]] || blocked "no single .ipa in $OUT/export. Run: $0 export"
  echo "${found[0]}"
}

validate() {
  local file words
  file="$(ipa)"
  words_of upload_login
  run xcrun altool --validate-app "$file" ${words[@]+"${words[@]}"}
}

upload() {
  local file words app="$OUT/ClusterNav.xcarchive/Products/Applications/ClusterNav.app" version build
  file="$(ipa)"
  words_of upload_login
  if [[ "${DRY_RUN:-}" != 1 ]]; then
    clean_tree || fail "the tree has changes that are not committed"
    # What is on the App Store has to be what is published.
    [[ -n "$(git -C "$ROOT" branch -r --contains HEAD)" ]] || fail "this commit has not been pushed"
  fi
  run xcrun altool --upload-package "$file" --wait ${words[@]+"${words[@]}"}
  [[ "${DRY_RUN:-}" != 1 ]] || return 0
  version="$(value "$app" CFBundleShortVersionString)"
  build="$(value "$app" CFBundleVersion)"
  echo "Uploaded ClusterNav $version ($build) from $(git -C "$ROOT" rev-parse --short HEAD)"
  # Not v…: that would publish the unsigned build on GitHub.
  echo "Suggested tag: git tag build-$version-$build"
}

check() {
  local archive="$OUT/check/ClusterNav.xcarchive"
  local app="$archive/Products/Applications/ClusterNav.app"
  check_notes
  check_entitlements
  prepare
  mkdir -p "$OUT/check"
  archive "$archive" "$OUT/check/archive.log"
  check_layout "$archive" "$app"
  check_info "$app"
  "$ROOT/scripts/privacy-check.sh" app "$app"
  { report "$app"; echo "RELEASE CHECK PASSED"; } | tee "$OUT/check/report.txt"
}

case "${1:-}" in
  check) check ;;
  links) links ;;
  archive) signed_archive ;;
  export) export_ipa ;;
  validate) validate ;;
  upload) upload ;;
  all) number_build; check; links; signed_archive; export_ipa; validate; upload ;;
  *) echo "usage: $0 [check|links|archive|export|validate|upload|all]" >&2; exit 64 ;;
esac
