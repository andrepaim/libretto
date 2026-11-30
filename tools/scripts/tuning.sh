#!/bin/bash
# Re-make the tuning-set timings of one recording from its recognition files, and the evidence
# without labels on them (docs/formats.md, Commands). Nothing is recognised here: run
# libretto_tools.recognise (or prepare) for each configuration first.
#
#   tools/scripts/tuning.sh <librivox_id> [config ...]
#
# Writes timing/tuning/<config>-<method>.json for methods A, B (configurations with token times)
# and C, then timing/tuning/evidence-summary.json and evidence-checked.json. Method C keeps the
# acoustic model's output in cache/emissions/, so a second run costs only the alignment.
# Run from the repository root with LIBRETTO_DATA set, the venv in tools/.venv.
set -euo pipefail
id=$1; shift
configs=("$@")
[ ${#configs[@]} -eq 0 ] && configs=(tiny-phone base-phone-tokens base-whole-tokens medium-gpu)
cd "$(dirname "$0")/.."
data=${LIBRETTO_DATA:-../data}
out="$data/recordings/$id/timing/tuning"
mkdir -p "$out"
timings=()
for config in "${configs[@]}"; do
  methods=(A C)
  if .venv/bin/python -c "import sys; from libretto_tools import recognise; sys.exit(0 if recognise.CONFIGS['$config'].tokens else 1)"; then
    methods=(A B C)
  fi
  for method in "${methods[@]}"; do
    .venv/bin/python -m libretto_tools.match "$id" --method "$method" --recognition "$config" \
      --out "$out/$config-$method.json" --emissions-cache
    timings+=(--timing "$out/$config-$method.json")
  done
done
.venv/bin/python -m libretto_tools.evidence summary "$id" "${timings[@]}" --json "$out/evidence-summary.json"
checked=()
for config in "${configs[@]}"; do checked+=(--timing "$out/$config-C.json"); done
.venv/bin/python -m libretto_tools.evidence checked "$id" "${checked[@]}" "${timings[@]/--timing/--witness}" \
  --json "$out/evidence-checked.json"
