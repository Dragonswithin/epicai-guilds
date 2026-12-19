#!/usr/bin/env bash
# Build Core's API before Guilds, using the sibling checkout's Paper pin.
# EPIC_AI_CORE_ROOT selects another checkout; EPIC_AI_CORE_API_JAR replaces
# the API build with an existing jar. Gradle failures stop the build.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
core="${EPIC_AI_CORE_ROOT:-../epicai_core}"
paper="$(awk -F= '$1 == "paperApiVersion" {print $2; exit}' "$core/gradle.properties")"
[[ -n "$paper" ]] || { echo "Missing Core paperApiVersion" >&2; exit 1; }
api="${EPIC_AI_CORE_API_JAR:-}"
if [[ -z "$api" ]]; then
    (cd "$core" && ./gradlew apiJar)
    version="$(sed -nE 's/.*CURRENT = new ApiVersion\(([0-9]+), ([0-9]+)\).*/\1.\2.0/p' \
        "$core/src/main/java/ai/epic/core/api/ApiVersion.java")"
    [[ -n "$version" ]] || { echo "Cannot determine Core API version" >&2; exit 1; }
    api="$core/build/libs/epicai-core-api-$version.jar"
fi
if (( $# == 0 )); then set -- build; fi
exec ./gradlew "$@" "-PpaperApiVersion=$paper" "-PepicAiCoreApiJar=$api"
