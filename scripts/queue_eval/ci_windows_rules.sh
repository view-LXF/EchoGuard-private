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
baseline=8000abe5d9b2cb2b309928a49eed54bfe23f27aa
for version in 8000abe current; do
    sources=()
    for name in "${source_files[@]}"; do
        file="desktop/src/$name.cs"
        if [[ $version == 8000abe ]]; then
            git show "$baseline:$file" > "$scratch/$name.cs"
            file="$scratch/$name.cs"
        fi
        sources+=("$file")
    done
    mcs -langversion:latest -r:System.Core -r:System.Web.Extensions -out:"$scratch/grid.exe" \
        "${sources[@]}" desktop/tests/TicketMatrix.cs
    python3 -B scripts/queue_eval/ticket_matrix.py "windows-$version" mono "$scratch/grid.exe"
done
