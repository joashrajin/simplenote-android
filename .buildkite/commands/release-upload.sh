#!/bin/bash -eu

echo "--- :arrow_down: Downloading Artifacts"
STEP=build
buildkite-agent artifact download "build/simplenote-*.apk" . --step "$STEP"
buildkite-agent artifact download "build/simplenote-*.apk.sha256" . --step "$STEP"

shopt -s nullglob
APK_PATHS=(build/simplenote-*.apk)
if [ "${#APK_PATHS[@]}" -ne 1 ]; then
  echo "Expected exactly one APK in build/, found ${#APK_PATHS[@]}."
  exit 1
fi

SHA256_PATHS=(build/simplenote-*.apk.sha256)
if [ "${#SHA256_PATHS[@]}" -ne 1 ]; then
  echo "Expected exactly one APK checksum in build/, found ${#SHA256_PATHS[@]}."
  exit 1
fi

ARTIFACT_PATH="${APK_PATHS[0]}"
APK_FILENAME="$(basename "$ARTIFACT_PATH")"
SHA256_PATH="build/${APK_FILENAME}.sha256"

if [ ! -f "$SHA256_PATH" ]; then
  echo "Missing expected release artifact: $SHA256_PATH"
  exit 1
fi

echo "--- :lock: Verifying APK Checksum"
(
  cd build
  sha256sum -c "$(basename "$SHA256_PATH")"
)

echo "--- :rubygems: Setting up Gems"
install_gems

"$(dirname "${BASH_SOURCE[0]}")/install-secrets.sh"

echo "--- :android: Upload to Play Store"
bundle exec fastlane upload_build_to_play_store \
  apk_path:"$ARTIFACT_PATH" \
  "beta:${1:-true}" # use first call param, default to true for safety
