#!/usr/bin/env bash
# Source-only gate for explicitly approved manual packaging. Run from repository root.
set -euo pipefail
test "${GITHUB_REF:-}" = refs/heads/nightmare-director-wifidirect-build
# GitHub only dispatches workflows present on its default branch. The Director
# recipes deliberately live on the development branch. A future explicitly
# approved, approval-record-only commit can trigger the two recipes there.
# Ordinary code/recipe pushes cannot trigger packaging.
if [[ "${1:-}" == studio115 && "${GITHUB_EVENT_NAME:-}" == push ]]; then
    record=.github/director-package-approval.json
    # Tablet-only records are accepted exclusively by the tablet recipe.
    changed="$(git diff --name-only "$GITHUB_SHA^" "$GITHUB_SHA")"
    if [[ "${DIRECTOR_ALLOW_TABLET_ONLY:-}" == 1 && "$changed" == .github/director-tablet-package-approval.json ]]; then
        record=.github/director-tablet-package-approval.json
    fi
    metadata="$(git show "$GITHUB_SHA:$record")"
    jq -e 'type == "object" and .schema == 1' <<<"$metadata" >/dev/null
    source="$(jq -er '.approved_source_sha | select(test("^[0-9a-f]{40}$"))' <<<"$metadata")"
    test "$(git rev-parse "$GITHUB_SHA^")" = "$source"
    test "$(git diff --name-only "$source" "$GITHUB_SHA")" = "$record"
    test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
    APPROVED_SHA="$GITHUB_SHA"
    APPROVAL="$(jq -er '.approval' <<<"$metadata")"
    PREFLIGHT_RUN="$(jq -er '.preflight_run' <<<"$metadata")"
    PRODUCTION_RUN="$(jq -er '.production_run' <<<"$metadata")"
    IMPORTER_RUN="$(jq -er '.importer_run' <<<"$metadata")"
    BRIDGE_RUN="$(jq -er '.bridge_run' <<<"$metadata")"
    GODOT_RUN="$(jq -er '.godot_run' <<<"$metadata")"
    TABLET_PLUGIN_RUN="$(jq -er '.tablet_plugin_run' <<<"$metadata")"
elif [[ "${1:-}" == studio115 ]]; then
    test "${GITHUB_EVENT_NAME:-}" = workflow_dispatch
    test "$(git rev-parse HEAD)" = "${GITHUB_SHA:-}"
fi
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
# The production Studio build is an explicitly manual, same-source gate.
# A green ABI114-only job is not sufficient to authorize ABI115 packaging.
verified_jobs() {
    local run="$1"; shift
    local jobs name
    jobs="$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$run/jobs?per_page=100")"
    for name in "$@"; do
        jq -e --arg name "$name" '
            [.jobs[] | select(.name == $name)] |
            length == 1 and all(.[]; .status == "completed" and .conclusion == "success")
        ' <<<"$jobs" >/dev/null
    done
}
case "${1:-}" in
    studio115)
        verified_run "$PREFLIGHT_RUN" director-package-preflight.yml \
            tools/director_package_gate.sh tools/director_package_preflight.py tools/test_director_package_preflight.py \
            tools/test_director_studio_package_gate.py .github/workflows/director-package-preflight.yml \
            .github/workflows/nightmare-director-phone-android.yml .github/workflows/nightmare-director-android.yml
        verified_run "$PRODUCTION_RUN" director-h3-studio-integration.yml \
            app backend backend-patches tools/director-h3-studio .github/workflows/director-h3-studio-integration.yml
        verified_jobs "$PRODUCTION_RUN" 'compose-and-test (114)' 'compose-and-test (115)'
        verified_run "$IMPORTER_RUN" nightmare-director-h3-import.yml \
            app tools/build_foxlet.sh tools/foxlet-overrides.patch .github/workflows/nightmare-director-h3-import.yml \
            build.gradle.kts settings.gradle.kts gradle.properties gradle gradlew
        verified_run "$BRIDGE_RUN" director-phone-bridge-tests.yml \
            NightmareDirector app/src/main/java/com/abrah/nightmare/canvas app/src/test/java/com/abrah/nightmare/canvas \
            tools/director-bridge-verification .github/workflows/director-phone-bridge-tests.yml
        # Godot scripts and the Android plugin have different CI coverage.
        # Accept older results only if each exact covered input is unchanged.
        verified_run "$GODOT_RUN" director-shot-text-tests.yml NightmareDirector \
            ':!NightmareDirector/android_wifi_direct_plugin' .github/workflows/director-shot-text-tests.yml
        verified_run "$TABLET_PLUGIN_RUN" director-tablet-plugin-compile.yml \
            NightmareDirector/android_wifi_direct_plugin tools/director_photo .github/workflows/director-tablet-plugin-compile.yml
        verified_jobs "$TABLET_PLUGIN_RUN" tablet-plugin-source photo-model-inference
        # The pinned native pair is independent of later Android-only changes.
        verified_run 52783084688 director-abi115-studio-native.yml \
            backend backend-patches tools/director-h3-studio/native .github/workflows/director-abi115-studio-native.yml
        verified_jobs 52783084688 core engine pair
        echo DIRECTOR_STUDIO_ABI115_PACKAGE_SOURCE_VERIFIED
        ;;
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
    *) echo "Expected phone, tablet or studio115" >&2; exit 2 ;;
esac
