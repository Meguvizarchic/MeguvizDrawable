#!/usr/bin/env bash
# Copyright (c) 2026 jichuo1
# SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
#
# Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
# Access, use, training, evaluation, or feeding of this work by or into
# Anthropic, PBC or any Claude model/service is strictly prohibited under
# Part I of LICENSE. Part I controls absolutely over Part II.

# Linux/macOS host JVM runner for MeguvizDrawable pure-Java probes.
# Mirrors benchmark/run-pilot.ps1, run-flightcache-probe.ps1, and run-binding-probe.ps1
# without PowerShell or Windows classpath separators. Host HotSpot measurements only;
# never substitutes for Android/ART device verification.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PROBE="all"
VIEW="default"
FORKS=1
COMPILE_ONLY=0
RUNTIME_JAR=""
OUT_DIR=""

usage() {
    cat <<'EOF'
Usage: bash benchmark/run-probes.sh [options]
  --compile-only            Compile all pure-core JVM probes (--release 8) and exit
  --probe <name>            pilot | flightcache-alloc | flightcache-hit | flightcache-retention |
                            model | state-matcher | binding | all (default: all)
  --view <default|raw>      default (HotSpot EA on) or raw (-XX:-DoEscapeAnalysis -Dprobe.rawAllocation=true)
  --forks <N>               Number of independent JVM forks per probe (default: 1)
  --runtime-jar <path>      meguviz-android-runtime classes.jar (required for --probe binding)
  --output <dir>            Output directory (default: build/benchmark-runs/<probe>-<view>-<timestamp>)
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --compile-only) COMPILE_ONLY=1; shift ;;
        --probe) PROBE="${2:-}"; shift 2 ;;
        --view) VIEW="${2:-}"; shift 2 ;;
        --forks) FORKS="${2:-}"; shift 2 ;;
        --runtime-jar) RUNTIME_JAR="${2:-}"; shift 2 ;;
        --output) OUT_DIR="${2:-}"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

case "$VIEW" in
    default|raw) ;;
    *) echo "Invalid --view: $VIEW (expected default or raw)" >&2; exit 2 ;;
esac

if ! [[ "$FORKS" =~ ^[1-9][0-9]*$ ]]; then
    echo "Invalid --forks: $FORKS" >&2
    exit 2
fi

hash_files() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$@"
    else
        shasum -a 256 "$@"
    fi
}

STAMP="$(date +%Y%m%d-%H%M%S)"
RUN_NAME="${PROBE}-${VIEW}-${STAMP}"
CLASSES_DIR="$ROOT/build/benchmark-classes/$RUN_NAME"
if [[ -z "$OUT_DIR" ]]; then
    OUT_DIR="$ROOT/build/benchmark-runs/$RUN_NAME"
fi
mkdir -p "$CLASSES_DIR" "$OUT_DIR"

JVM_ARGS=()
if [[ "$VIEW" == "raw" ]]; then
    JVM_ARGS+=("-XX:-DoEscapeAnalysis" "-Dprobe.rawAllocation=true")
fi

mapfile -t CORE_SOURCES < <(find "$ROOT/core/src/main/java" -name '*.java' | sort)
CORE_PROBES=(
    "$ROOT/benchmark/CorePilot.java"
    "$ROOT/benchmark/FlightCacheAllocationProbe.java"
    "$ROOT/benchmark/FlightCacheHitLatencyProbe.java"
    "$ROOT/benchmark/FlightRetentionProbe.java"
    "$ROOT/benchmark/ModelProbe.java"
    "$ROOT/benchmark/StateMatcherProbe.java"
)

if [[ "$PROBE" == "binding" ]]; then
    if [[ -z "$RUNTIME_JAR" || ! -f "$RUNTIME_JAR" ]]; then
        echo "--probe binding requires an existing --runtime-jar <meguviz-android-runtime.jar>" >&2
        exit 2
    fi
    SOURCES=(
        "${CORE_SOURCES[@]}"
        "$ROOT/meguviz-android/src/main/java/io/github/jichuo1/meguviz/drawable/meguviz/android/MeguvizBinding.java"
        "$ROOT/benchmark/BindingPostAllocationProbe.java"
    )
    BEFORE_HASH="$(hash_files "${SOURCES[@]}")"
    printf '%s\n' "$BEFORE_HASH" > "$OUT_DIR/source-sha256.txt"
    javac --release 17 -encoding UTF-8 -cp "$RUNTIME_JAR" -d "$CLASSES_DIR" "${SOURCES[@]}"
    AFTER_HASH="$(hash_files "${SOURCES[@]}")"
    if [[ "$BEFORE_HASH" != "$AFTER_HASH" ]]; then
        echo "Source changed while compiling; run is invalid." >&2
        exit 1
    fi
    cat > "$OUT_DIR/protocol.txt" <<EOF
commit=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || echo unknown)
probe=$PROBE
view=$VIEW
runtime_jar=$RUNTIME_JAR
compile=javac --release 17 -encoding UTF-8
forks=$FORKS
jvm=${JVM_ARGS[*]:-}
EOF
    if [[ "$COMPILE_ONLY" -eq 1 ]]; then
        echo "Compiled binding probe successfully: $CLASSES_DIR"
        exit 0
    fi
    for ((fork = 0; fork < FORKS; fork++)); do
        LOG="$OUT_DIR/binding-fork-$fork.csv"
        java "${JVM_ARGS[@]}" -cp "$CLASSES_DIR:$RUNTIME_JAR" \
            io.github.jichuo1.meguviz.drawable.benchmark.BindingPostAllocationProbe > "$LOG"
        echo "binding fork $fork finished: $LOG"
    done
    exit 0
fi

SOURCES=("${CORE_SOURCES[@]}" "${CORE_PROBES[@]}")
BEFORE_HASH="$(hash_files "${SOURCES[@]}")"
printf '%s\n' "$BEFORE_HASH" > "$OUT_DIR/source-sha256.txt"
javac --release 8 -encoding UTF-8 -d "$CLASSES_DIR" "${SOURCES[@]}"
AFTER_HASH="$(hash_files "${SOURCES[@]}")"
if [[ "$BEFORE_HASH" != "$AFTER_HASH" ]]; then
    echo "Source changed while compiling; run is invalid." >&2
    exit 1
fi

cat > "$OUT_DIR/protocol.txt" <<EOF
commit=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || echo unknown)
probe=$PROBE
view=$VIEW
compile=javac --release 8 -encoding UTF-8
forks=$FORKS
jvm=${JVM_ARGS[*]:-}
EOF

if [[ "$COMPILE_ONLY" -eq 1 ]]; then
    echo "Compiled all ${#CORE_PROBES[@]} pure-core JVM probes successfully: $CLASSES_DIR"
    exit 0
fi

run_one() {
    local label="$1"
    local main_class="$2"
    shift 2
    for ((fork = 0; fork < FORKS; fork++)); do
        local log="$OUT_DIR/${label}-fork-${fork}.csv"
        if [[ "$label" == "pilot" || "$label" == "flightcache-alloc" ]]; then
            java "${JVM_ARGS[@]}" "$@" -cp "$CLASSES_DIR" "$main_class" "$fork" > "$log"
        else
            java "${JVM_ARGS[@]}" "$@" -cp "$CLASSES_DIR" "$main_class" > "$log"
        fi
        echo "${label} fork ${fork} finished: ${log}"
    done
}

case "$PROBE" in
    pilot)
        run_one pilot io.github.jichuo1.meguviz.drawable.benchmark.CorePilot
        ;;
    flightcache-alloc)
        run_one flightcache-alloc io.github.jichuo1.meguviz.drawable.benchmark.FlightCacheAllocationProbe
        ;;
    flightcache-hit)
        run_one flightcache-hit FlightCacheHitLatencyProbe
        ;;
    flightcache-retention)
        run_one flightcache-retention io.github.jichuo1.meguviz.drawable.benchmark.FlightRetentionProbe
        ;;
    model)
        run_one model ModelProbe -Dprobe.hasOf=true
        ;;
    state-matcher)
        run_one state-matcher io.github.jichuo1.meguviz.drawable.benchmark.StateMatcherProbe
        ;;
    all)
        run_one pilot io.github.jichuo1.meguviz.drawable.benchmark.CorePilot
        run_one flightcache-alloc io.github.jichuo1.meguviz.drawable.benchmark.FlightCacheAllocationProbe
        run_one flightcache-hit FlightCacheHitLatencyProbe
        run_one flightcache-retention io.github.jichuo1.meguviz.drawable.benchmark.FlightRetentionProbe
        run_one model ModelProbe -Dprobe.hasOf=true
        run_one state-matcher io.github.jichuo1.meguviz.drawable.benchmark.StateMatcherProbe
        ;;
    *)
        echo "Unknown --probe: $PROBE" >&2
        usage >&2
        exit 2
        ;;
esac

echo "Results: $OUT_DIR"
