#!/usr/bin/env bash
# Temporary probe: edits one project file at a time and reports whether the unit test task ran or reused the cache.
set -uo pipefail
S=Simplenote; R=$S/src/main/res; P=$S/src/release/generated/baselineProfiles
TESTS=(ProguardRulesTest BaselineProfileRulesTest BackupRulesTest PasscodeBackupIsolationTest StyleOverlayTest
  LocaleFoldersTest ProgressDialogScreenshotTest)
ARGS=(); for t in "${TESTS[@]}"; do ARGS+=(--tests "*.$t"); done
OUT=${GITHUB_STEP_SUMMARY:-/dev/stdout}

run() { # label, gradle task
  rm -rf $S/build/test-results/testDebugUnitTest $S/build/reports/tests
  ./gradlew --console=plain --continue ":Simplenote:$2" "${ARGS[@]}" > /tmp/run.log 2>&1; local rc=$?
  local state; state=$(grep -E '^> Task :Simplenote:testDebugUnitTest' /tmp/run.log | sed 's/.*testDebugUnitTest//' | sort -u | tr '\n' ' ')
  grep -q '^> Task :Simplenote:testDebugUnitTest' /tmp/run.log || state=" NOT REACHED"
  [ -z "${state// /}" ] && state=" ran"
  local failed; failed=$(grep -E '^[A-Za-z0-9_.]+ > .* FAILED' /tmp/run.log | sed 's/ FAILED//;s/.*simplenote\.//' | sort -u | head -4 | paste -sd';')
  echo "RESULT | $MODE | $1 |$state | exit $rc | ${failed}" | tee -a "$OUT"
  [ "$state" = " NOT REACHED" ] && tail -40 /tmp/run.log
  return 0
}
restore() { git checkout -q -- Simplenote; git clean -fdq Simplenote/src; [ "$MODE" = before ] && git checkout -q "$OLD" -- Simplenote/build.gradle && git reset -q; return 0; }
probe() { # label, edit command
  eval "$2"; echo "--- $1"; git status --short Simplenote/src Simplenote/proguard-rules.pro | head -4
  run "$1" verifyRoborazziDebug; restore
}

OLD=15c28fd0272490f67f0c6d10cb00886422ca90ac
restore
run "no change, first run" verifyRoborazziDebug
run "no change, second run" verifyRoborazziDebug

if [ "$GROUP" = a ]; then
  probe "proguard-rules.pro: Stat keep rule removed" "sed -i '/-keepnames class com.automattic.simplenote.analytics/d' $S/proguard-rules.pro"
  probe "note-list-rows.txt: package-wide rule added" "echo 'HSPLcom/automattic/simplenote/**;->**(**)**' >> $S/src/main/baselineProfiles/note-list-rows.txt"
  probe "baseline-prof.txt: package-wide rule added" "echo 'HSPLcom/automattic/simplenote/**;->**(**)**' >> $P/baseline-prof.txt"
  probe "startup-prof.txt: missing class added" "echo 'Lcom/automattic/simplenote/NoSuchClass;' >> $P/startup-prof.txt"
  probe "golden replaced by another image" "cp $S/src/test/screenshots/info_sheet_light_default.png $S/src/test/screenshots/progress_dialog_light_default.png"
  run "no change, after all cases" verifyRoborazziDebug
  G=$S/src/test/screenshots/progress_dialog_light_default.png
  for n in first second; do
    cp $S/src/test/screenshots/info_sheet_light_default.png $G
    run "record over a wrong golden, $n time" recordRoborazziDebug
    cmp -s $G $S/src/test/screenshots/info_sheet_light_default.png && w="golden NOT rewritten" || w="golden rewritten"
    echo "RESULT | $MODE | $w" | tee -a "$OUT"
    restore
  done
else
  probe "backup_rules.xml: simperium.xml exclusion removed" "sed -i '/simperium.xml/d' $R/xml/backup_rules.xml"
  probe "data_extraction_rules.xml: passcode exclusion removed" "sed -i '/passcode_lock.xml\"/d' $R/xml/data_extraction_rules.xml"
  probe "locales_config.xml: Swedish removed" "sed -i '/name=\"sv\"/d' $R/xml/locales_config.xml"
  probe "values/style_overlays.xml: item removed" "sed -i '0,/name=\"colorAccent\"/{/name=\"colorAccent\"/d}' $R/values/style_overlays.xml"
  probe "values-night/styles.xml: item removed" "sed -i '/<style name=\"Style.Black\"/,/<.style>/{/name=\"colorAccent\"/d}' $R/values-night/styles.xml"
  probe "values-pt-rBR renamed to values-b+pt+BR" "mv $R/values-pt-rBR $R/values-b+pt+BR"
  probe "values-zh link replaced by a copy" "rm $R/values-zh; cp -r $R/values-zh-rCN $R/values-zh"
  run "no change, after all cases" verifyRoborazziDebug
fi
