#!/usr/bin/env bash
# Source-only gate for explicitly approved manual packaging. Run from repository root.
set -euo pipefail
test "${GITHUB_REF:-}" = refs/heads/nightmare-director-wifidirect-build
test "${APPROVED_SHA:-}" = "${GITHUB_SHA:-}"
test "${APPROVAL:-}" = 'ALL APPROVED FEATURES VERIFIED'
# Require the selected workflow, branch and successful result. Allow earlier
# verified commits only when all relevant tracked inputs are byte-identical.
verified_run() {
    local run="$1" workflow="$2"; shift 2
    [[ "$run" =~ ^[1-9][0-9]*$ ]]
    local metadata head
    metadata="$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$run")"
    head="$(jq -er --arg path ".github/workflows/$workflow" '
      select(.path == $path and .head_branch == "nightmare-director-wifidirect-build"
        and .status == "completed" and .conclusion == "success") | .head_sha' <<<"$metadata")"
    [[ "$head" =~ ^[0-9a-f]{40}$ ]]
    git merge-base --is-ancestor "$head" "$GITHUB_SHA"
    git diff --exit-code "$head" "$GITHUB_SHA" -- "$@"
}
case "${1:-}" in
    tablet)
        verified_run "$GODOT_RUN" director-shot-text-tests.yml NightmareDirector .github/workflows/director-shot-text-tests.yml
        verified_run "$TABLET_PLUGIN_RUN" director-tablet-plugin-compile.yml NightmareDirector/android_wifi_direct_plugin .github/workflows/director-tablet-plugin-compile.yml
        ;;
    phone)
        verified_run "$IMPORTER_RUN" nightmare-director-h3-import.yml app tools/build_foxlet.sh tools/foxlet-overrides.patch .github/workflows/nightmare-director-h3-import.yml
        verified_run "$BRIDGE_RUN" director-phone-bridge-tests.yml NightmareDirector app/src/main/java/com/abrah/nightmare/canvas app/src/test/java/com/abrah/nightmare/canvas tools/director-bridge-verification .github/workflows/director-phone-bridge-tests.yml
        verified_run "$BACKEND_RUN" backend.yml backend .github/workflows/backend.yml
        verified_run "$ENGINE_RUN" dit-engine.yml backend-patches/dit .github/workflows/dit-engine.yml
        ;;
    *) echo "Expected phone or tablet" >&2; exit 2 ;;
esac
