#!/usr/bin/env bash
# C# decision paths only. Do not load a recognizer, record, or play audio.
set -euo pipefail
cd "$(dirname "$0")/../.."
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
source_files=(EchoGuardDspAndAi AuthenticatedSyncCodec QueueNumberMatcher SpeechEventTracker DialectReviewPolicy NoiseReview)
for version in before current; do
    sources=()
    defines=()
    if [[ $version == before ]]; then defines+=(-define:PAIR_BASELINE); fi
    for name in "${source_files[@]}"; do
        file="desktop/src/$name.cs"
        if [[ $version == before ]]; then
            git show "4bce4a446c2bbd994b5353c8c441eb61ba07f34f:$file" > "$scratch/$name.cs"
            file="$scratch/$name.cs"
        fi
        sources+=("$file")
    done
    mcs "${defines[@]}" -langversion:latest -r:System.Core -r:System.Web.Extensions -out:"$scratch/$version.exe" \
        "${sources[@]}" desktop/tests/QueuePairRegression.cs
    mono "$scratch/$version.exe" "$version"
done
