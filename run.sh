#!/usr/bin/env bash
# One command to run the queue or the eval.
#   ./run.sh queue   # triage every order, print audit records + summary
#   ./run.sh eval    # assert decisions against the golden set (exit 1 on mismatch)
# Defaults to `queue`. Runs fully offline against the stub LLM.
set -euo pipefail

cmd="${1:-queue}"
dir="${2:-files}"

exec ./mvnw -q compile exec:java -Dexec.args="${cmd} ${dir}"
