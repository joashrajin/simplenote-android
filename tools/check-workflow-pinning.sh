#!/usr/bin/env bash
set -euo pipefail

workflows_dir="${1:-.github/workflows}"

if [[ ! -d "$workflows_dir" ]]; then
  echo "Workflows directory not found: $workflows_dir" >&2
  exit 1
fi

uses_regex='^[[:space:]]*(-[[:space:]]+)?uses:[[:space:]]*(.+)$'
sha_regex='@[0-9a-f]{40}$'

violations=0
files_checked=0

while IFS= read -r file; do
  files_checked=$((files_checked + 1))
  line_num=0

  while IFS= read -r line || [[ -n "$line" ]]; do
    line_num=$((line_num + 1))
    line="${line%$'\r'}"

    if [[ "$line" =~ $uses_regex ]]; then
      ref="${BASH_REMATCH[2]}"
      # Strip inline comment
      ref="${ref%%#*}"
      # Trim leading and trailing whitespace
      ref="${ref#"${ref%%[![:space:]]*}"}"
      ref="${ref%"${ref##*[![:space:]]}"}"
      # Strip surrounding single or double quotes
      ref="${ref#\"}"
      ref="${ref%\"}"
      ref="${ref#\'}"
      ref="${ref%\'}"

      # Allow local repository action paths
      if [[ "$ref" == ./* ]]; then
        continue
      fi

      if [[ ! "$ref" =~ $sha_regex ]]; then
        message="Unpinned GitHub Actions reference '${ref}' — pin external actions and reusable workflows to a 40-character commit SHA."
        if [[ "${GITHUB_ACTIONS:-}" == "true" ]]; then
          echo "::error file=${file},line=${line_num}::${message}"
        else
          echo "${file}:${line_num}: ${message}" >&2
        fi
        violations=$((violations + 1))
      fi
    fi
  done < "$file"
done < <(find "$workflows_dir" -type f \( -name '*.yml' -o -name '*.yaml' \) | sort)

if [[ "$files_checked" -eq 0 ]]; then
  echo "No workflow files found in ${workflows_dir}." >&2
  exit 1
fi

if [[ "$violations" -gt 0 ]]; then
  echo "Found ${violations} unpinned GitHub Actions reference(s) across ${files_checked} workflow file(s)." >&2
  exit 1
fi

echo "All external GitHub Actions references in ${files_checked} workflow file(s) are pinned to 40-character commit SHAs."
