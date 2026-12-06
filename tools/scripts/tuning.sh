#!/bin/bash
# Re-make the tuning-set timings of one recording from its recognition files, and the evidence
# without labels on them (docs/formats.md, Commands). Nothing is recognised here: run
# libretto_tools.recognise (or prepare) for each configuration first.
#
#   tools/scripts/tuning.sh <librivox_id> [config ...] [--with config ...]
#
# Writes timing/tuning/<config>-<method>.json for methods A, B (configurations with token times)
# and C, then timing/tuning/evidence-summary.json and evidence-checked.json. Method C keeps the
# acoustic model's output in cache/emissions/, so a second run costs only the alignment.
# The configurations after --with are not matched again: their timings already in timing/tuning/
# are put into the evidence with the new ones, before them.
# Run from the repository root with LIBRETTO_DATA set, the venv in tools/.venv (or the
# interpreter named by LIBRETTO_PYTHON).
set -euo pipefail
id=$1; shift
configs=(); with=()
while [ $# -gt 0 ]; do
  if [ "$1" = --with ]; then shift; with+=("$@"); break; fi
  configs+=("$1"); shift
done
[ ${#configs[@]} -eq 0 ] && configs=(tiny-phone base-phone-tokens base-whole-tokens medium-gpu)
cd "$(dirname "$0")/.."
python=${LIBRETTO_PYTHON:-.venv/bin/python}
data=${LIBRETTO_DATA:-../data}
out="$data/recordings/$id/timing/tuning"
mkdir -p "$out"
methods_of() {  # fails for an unknown configuration; the name is an argument, never part of the code
  "$python" -c 'import sys
from libretto_tools import recognise
config = recognise.CONFIGS.get(sys.argv[1])
if config is None:
    sys.exit(f"unknown configuration {sys.argv[1]!r}; known: {sorted(recognise.CONFIGS)}")
print("A B C" if config.tokens else "A C")' "$1"
}
timings=()
for config in "${with[@]}"; do
  methods=$(methods_of "$config")
  for method in $methods; do
    [ -f "$out/$config-$method.json" ] || { echo "error: --with $config: $out/$config-$method.json is missing" >&2; exit 1; }
    timings+=(--timing "$out/$config-$method.json")
  done
done
for config in "${configs[@]}"; do
  methods=$(methods_of "$config")
  for method in $methods; do
    "$python" -m libretto_tools.match "$id" --method "$method" --recognition "$config" \
      --out "$out/$config-$method.json" --emissions-cache
    timings+=(--timing "$out/$config-$method.json")
  done
done
"$python" -m libretto_tools.evidence summary "$id" "${timings[@]}" --json "$out/evidence-summary.json"
checked=()
for config in "${with[@]}" "${configs[@]}"; do checked+=(--timing "$out/$config-C.json"); done
"$python" -m libretto_tools.evidence checked "$id" "${checked[@]}" "${timings[@]/--timing/--witness}" \
  --json "$out/evidence-checked.json"
