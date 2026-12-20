#!/usr/bin/env bash
# Run the Android decision code on a plain JDK. No app, microphone, emulator or ASR.
set -euo pipefail
cd "$(dirname "$0")/../.."
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
# Resolve the same runtime versions that replay-review.py uses. The wrapper also
# supplies the Kotlin compiler used by verify_baseline.py. Avoid configuring AGP.
echo "rootProject.name = 'pair-check'" > "$scratch/settings.gradle"
cat > "$scratch/build.gradle" <<'GRADLE'
repositories { mavenCentral() }
configurations { pairs }
dependencies {
    pairs 'org.jetbrains.kotlin:kotlin-stdlib:1.9.24'
    pairs 'com.belerweb:pinyin4j:2.5.1'
    pairs 'junit:junit:4.13.2'
}
tasks.register('resolvePairs') {
    doLast {
        file('compiler').text = new File(gradle.gradleHomeDir, 'lib/*').path
        file('classpath').text = configurations.pairs.asPath
    }
}
GRADLE
bash gradlew -p "$scratch" --no-daemon --quiet resolvePairs
compiler=$(cat "$scratch/compiler")
cp=$(cat "$scratch/classpath")
# The same compile-time marker as the archived baseline. No UI is evaluated.
printf 'package androidx.compose.runtime\nannotation class Immutable\n' > "$scratch/Immutable.kt"
main=app/src/main/java/com/echoguard/app/core
test=app/src/test/java/com/echoguard/app
domain=(BoundedReviewQueue BroadcastChangeDetector HotwordModels MonitoringMode SpeechEventTracker SpeechMatchPolicy QueueNumberMatcher PinyinFuzzyMatcher NoiseReviewPolicy DialectReviewPolicy
        QueueCallReview NoiseReviewPipeline QueueClues QueueComparison QueueDelivery QueueGuard QueuePrefixReview)
tests=(QueueConflictTest SpeechEventTrackerTest WatchTaskLifecycleTest DialectReviewPolicyTest NoiseReviewTest PinyinFuzzyMatcherTest
       ReviewBudgetTest BoundedReviewQueueTest StreamingRegressionTest CircularAudioBufferTest QueueCallReviewTest QueueCluesTest QueueDeliveryTest QueueDestinationTest QueueGuardTest QueuePrefixReviewTest)
sources=("$scratch/Immutable.kt" "$test/TicketMatrix.kt" "$test/ReviewReplay.kt" "$main/audio/"{CircularAudioBuffer,TwoStageVadGate,FarFieldAudioBooster,NoiseReviewFilter,SpectralVoiceEnhancer,QueueRetryAudio}.kt)
for name in "${domain[@]}"; do sources+=("$main/domain/$name.kt"); done
for name in "${tests[@]}"; do sources+=("$test/$name.kt"); done
# replay-review.py accepts normal Gradle output. Never replace an existing build.
out=app/build/tmp/kotlin-classes/debugUnitTest
if [[ -e $out ]]; then echo "Use a clean runner for the standalone JVM check." >&2; exit 1; fi
mkdir -p "$out"
trap 'rm -rf -- "$scratch" "$out"' EXIT
java -Dfile.encoding=UTF-8 -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -cp "$cp" -d "$out" "${sources[@]}"
java -cp "$out:$cp" org.junit.runner.JUnitCore "${tests[@]/#/com.echoguard.app.}"
# Isolate the rejected location check. Replay its actual code on the same 20 turns.
rejected=c8b9ef1b60bd2180b3f6e6ded089d6cd2b54c06c
prior=("$scratch/Immutable.kt")
for file in "${sources[@]}"; do
    case "$file" in
        app/src/main/*|*/ReviewReplay.kt)
            dest="$scratch/${file##*/}"
            git show "$rejected:$file" > "$dest"
            prior+=("$dest")
            ;;
    esac
done
java -Dfile.encoding=UTF-8 -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -cp "$cp" -d "$scratch/rejected/debugUnitTest" "${prior[@]}"
python3 -B -X utf8 scripts/queue_eval/turn_regression.py "$scratch/rejected"
# Compile the last accepted and rejected revisions independently. Both get
# exactly the same transcript IDs and targets as the current production path.
compile_comparison() {
    local revision=$1 target=$2 file dest
    local units=("$scratch/Immutable.kt" "$test/TicketMatrix.kt")
    mkdir "$target"
    for file in "${sources[@]}"; do
        case "$file" in
            app/src/main/*|*/ReviewReplay.kt)
                dest="$target/${file##*/}"
                git show "$revision:$file" > "$dest"
                units+=("$dest")
                ;;
        esac
    done
    java -Dfile.encoding=UTF-8 -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -no-stdlib -no-reflect -jvm-target 17 -cp "$cp" -d "$target/debugUnitTest" "${units[@]}"
}
compile_comparison 8000abe5d9b2cb2b309928a49eed54bfe23f27aa "$scratch/8000abe"
compile_comparison ffaf39696612e092f2e2dd3b80bc5dc8ddd8aa58 "$scratch/ffaf396"
python3 -B scripts/queue_eval/ticket_matrix.py android-8000abe \
    java -cp "$scratch/8000abe/debugUnitTest:$cp" com.echoguard.app.TicketMatrix
python3 -B scripts/queue_eval/ticket_matrix.py android-current \
    java -cp "$out:$cp" com.echoguard.app.TicketMatrix
QUEUE_COMPARISONS="$scratch" python3 -B -X utf8 scripts/queue_eval/verify_all.py --kotlin
