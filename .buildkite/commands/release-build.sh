#!/bin/bash -eu

echo "--- :rubygems: Setting up Gems"
install_gems

"$(dirname "${BASH_SOURCE[0]}")/install-secrets.sh"

echo "--- :hammer_and_wrench: Building app"
bundle exec fastlane build_for_distribution

echo "--- :lock: Generating APK checksum and provenance manifest"

OUTPUT_DIR="build"
shopt -s nullglob
APK_PATHS=("$OUTPUT_DIR"/*.apk)

if [ "${#APK_PATHS[@]}" -eq 0 ]; then
  echo "Found no APK in $OUTPUT_DIR."
  exit 1
fi

if [ "${#APK_PATHS[@]}" -gt 1 ]; then
  echo "Found more than one APK in $OUTPUT_DIR."
  exit 1
fi

APK_PATH="${APK_PATHS[0]}"
APK_FILENAME="$(basename "$APK_PATH")"
APK_BASENAME="${APK_FILENAME%.apk}"
SHA256_PATH="$OUTPUT_DIR/${APK_FILENAME}.sha256"
PROVENANCE_PATH="$OUTPUT_DIR/${APK_BASENAME}.provenance.json"

(
  cd "$OUTPUT_DIR"
  sha256sum "$APK_FILENAME" > "${APK_FILENAME}.sha256"
)

APK_SHA256="$(awk '{print $1}' "$SHA256_PATH")"
APP_VERSION="$(awk -F= '$1 == "versionName" { gsub(/^[[:space:]]+|[[:space:]]+$/, "", $2); print $2 }' version.properties)"
BUILD_CODE="$(awk -F= '$1 == "versionCode" { gsub(/^[[:space:]]+|[[:space:]]+$/, "", $2); print $2 }' version.properties)"

ruby -rjson -e '
  provenance = {
    artifact: ARGV[0],
    version: ARGV[1],
    build_code: Integer(ARGV[2], 10),
    sha256: ARGV[3],
    buildkite_commit: ENV["BUILDKITE_COMMIT"],
    buildkite_branch: ENV["BUILDKITE_BRANCH"],
    buildkite_build_url: ENV["BUILDKITE_BUILD_URL"],
    buildkite_pipeline_slug: ENV["BUILDKITE_PIPELINE_SLUG"]
  }
  File.write(ARGV[4], "#{JSON.pretty_generate(provenance)}\n")
' "$APK_FILENAME" "$APP_VERSION" "$BUILD_CODE" "$APK_SHA256" "$PROVENANCE_PATH"

# Existing download links use the unversioned name
cp "$APK_PATH" "$OUTPUT_DIR/simplenote.apk"
