#!/bin/bash -eu

echo "--- :arrow_down: Downloading Artifacts"
STEP=build
buildkite-agent artifact download "build/simplenote.apk" . --step "$STEP"
buildkite-agent artifact download "build/simplenote-*.apk" . --step "$STEP"
buildkite-agent artifact download "build/simplenote-*.apk.sha256" . --step "$STEP"
buildkite-agent artifact download "build/simplenote-*.provenance.json" . --step "$STEP"

shopt -s nullglob
APK_PATHS=(build/simplenote-*.apk)
if [ "${#APK_PATHS[@]}" -ne 1 ]; then
  echo "Expected exactly one APK in build/, found ${#APK_PATHS[@]}."
  exit 1
fi

APK_PATH="${APK_PATHS[0]}"
APK_FILENAME="$(basename "$APK_PATH")"
APK_BASENAME="${APK_FILENAME%.apk}"
SHA256_PATH="build/${APK_FILENAME}.sha256"
PROVENANCE_PATH="build/${APK_BASENAME}.provenance.json"
PUBLIC_APK_PATH="build/simplenote.apk"

for required_file in "$SHA256_PATH" "$PROVENANCE_PATH" "$PUBLIC_APK_PATH"; do
  if [ ! -f "$required_file" ]; then
    echo "Missing expected release artifact: $required_file"
    exit 1
  fi
done

echo "--- :lock: Verifying APK Checksum"
(
  cd build
  sha256sum -c "$(basename "$SHA256_PATH")"
)
if ! cmp -s "$APK_PATH" "$PUBLIC_APK_PATH"; then
  echo "$PUBLIC_APK_PATH differs from $APK_PATH."
  exit 1
fi

echo "--- :rubygems: Setting up Gems"
install_gems

echo "--- :github: Create GitHub release"
bundle exec fastlane create_release_on_github \
  release_assets:"$PUBLIC_APK_PATH,$APK_PATH,$SHA256_PATH,$PROVENANCE_PATH" \
  "beta:${1:-true}" # use first call param, default to true for safety
