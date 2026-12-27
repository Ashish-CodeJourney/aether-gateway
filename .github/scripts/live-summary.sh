#!/usr/bin/env bash
# Renders the live provider verification results as Markdown: a provider x
# check table, then the reason for every failed and skipped cell.
#
#   live-summary.sh <results-dir>
#
# <results-dir> holds the *.tsv files written by the live suite
# (:gateway-live-tests:liveTest) and by the workflow's gate step, one
# "provider<TAB>check<TAB>status<TAB>detail" line per result. A check of "*"
# applies its status to every check of that provider. Prints to stdout and,
# when GITHUB_OUTPUT is set, appends passed=/failed=/skipped= cell counts.
#
# Details come from provider error bodies, so they are only ever printed
# inside a fenced code block: nothing in them can render, link or mention.
set -euo pipefail

results_dir="${1:?usage: live-summary.sh <results-dir>}"
# Column order; LiveSummaryScriptTest keeps it equal to the suite's checks.
checks="chat streaming tool-call error embeddings usage batch"
counts_file="${GITHUB_OUTPUT:-/dev/null}"

files=()
while IFS= read -r file; do
  files+=("$file")
done < <(find "$results_dir" -type f -name '*.tsv' | LC_ALL=C sort)

if [ "${#files[@]}" -eq 0 ]; then
  echo "No live verification results were produced."
  printf 'passed=0\nfailed=0\nskipped=0\n' >> "$counts_file"
  exit 0
fi

cat "${files[@]}" | LC_ALL=C sort -s -t "$(printf '\t')" -k1,1 | awk -F '\t' -v checks="$checks" -v counts_file="$counts_file" '
  BEGIN { column_count = split(checks, column, " ") }
  NF < 3 { next }
  {
    provider = $1
    if (!(provider in seen)) { seen[provider] = 1; providers[++provider_count] = provider }
    detail = $4
    gsub(/```/, "` ` `", detail)
    if ($2 == "*") {
      for (i = 1; i <= column_count; i++) { cell[provider, column[i]] = $3 }
      where = provider
    } else {
      cell[provider, $2] = $3
      where = provider " / " $2
    }
    if ($3 == "fail") { failures[++failure_count] = where ": " detail }
    if ($3 == "skipped") { skips[++skip_count] = where ": " detail }
  }
  END {
    header = "| Provider |"; rule = "|---|"
    for (i = 1; i <= column_count; i++) { header = header " " column[i] " |"; rule = rule "---|" }
    print header; print rule
    for (p = 1; p <= provider_count; p++) {
      row = "| `" providers[p] "` |"
      for (i = 1; i <= column_count; i++) {
        status = cell[providers[p], column[i]]
        if (status == "pass") { passed++; shown = "pass" }
        else if (status == "fail") { failed++; shown = "**FAIL**" }
        else if (status == "skipped") { skipped++; shown = "skipped" }
        else { shown = "-" }
        row = row " " shown " |"
      }
      print row
    }
    if (failure_count > 0) {
      print ""; print "### Failed"; print ""; print "```text"
      for (f = 1; f <= failure_count; f++) { print failures[f] }
      print "```"
    }
    if (skip_count > 0) {
      print ""; print "<details><summary>Why checks were skipped</summary>"; print ""; print "```text"
      for (s = 1; s <= skip_count; s++) { print skips[s] }
      print "```"; print ""; print "</details>"
    }
    printf "passed=%d\nfailed=%d\nskipped=%d\n", passed, failed, skipped >> counts_file
  }'
