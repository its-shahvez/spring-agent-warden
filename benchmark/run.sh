#!/usr/bin/env bash
# Phase 6a false-positive benchmark. Uses only java, git and ./mvnw.
# Usage (from anywhere):  benchmark/run.sh [scan options...]
#   default: --all -n 300 --timeout 120
#   e.g.     benchmark/run.sh --repo spring-petclinic -n 20
set -euo pipefail

cd "$(dirname "$0")/.."

./mvnw -q verify

if [ "$#" -eq 0 ]; then
  set -- --all -n 300 --timeout 120
fi

rc=0
java -jar warden-bench/target/warden-bench.jar scan "$@" || rc=$?
# Summarize whatever finished, even if one repo failed.
java -jar warden-bench/target/warden-bench.jar summarize
exit "$rc"
