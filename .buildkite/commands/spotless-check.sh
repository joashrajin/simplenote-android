#!/usr/bin/env bash
set -euo pipefail

echo "--- :sparkles: Kotlin formatting"

if [ -n "${BUILDKITE_PULL_REQUEST_BASE_BRANCH:-}" ]; then
  git fetch --no-tags origin "+refs/heads/${BUILDKITE_PULL_REQUEST_BASE_BRANCH}:refs/remotes/origin/${BUILDKITE_PULL_REQUEST_BASE_BRANCH}"
  RATCHET_REF="origin/${BUILDKITE_PULL_REQUEST_BASE_BRANCH}"
else
  if ! git rev-parse --verify --quiet HEAD~1 >/dev/null; then
    if [ "$(git rev-parse --is-shallow-repository)" = "true" ]; then
      git fetch --no-tags --deepen=1 origin
    else
      git fetch --no-tags --depth=2 origin "${BUILDKITE_BRANCH:-HEAD}"
    fi
  fi
  RATCHET_REF="HEAD~1"
fi

echo "Using Spotless ratchet ref: $RATCHET_REF"
./gradlew --stacktrace spotlessCheck -PspotlessRatchetFrom="$RATCHET_REF"
