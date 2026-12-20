#!/usr/bin/env bash
# Gathers verdict4j's reports below the current directory into the job summary, and posts their
# summaries as one pull request comment, updated in place. Never fails the job: the build's own
# step says whether it passed. See action.yml.
set -uo pipefail

key=$(printf '%s' "${VERDICT4J_KEY:-verdict4j}" | tr -c 'A-Za-z0-9._-' '_')
marker="<!-- verdict4j:$key -->"
step_summary="${GITHUB_STEP_SUMMARY:-/dev/null}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# A comment holds 65,536 characters, and a character is at least a byte; a step's summary, 1 MiB.
comment_limit=60000
summary_limit=1000000

if [ -n "${VERDICT4J_MAVEN:-}" ]; then
  read -r -a maven <<< "$VERDICT4J_MAVEN"
elif [ -f ./mvnw ]; then
  maven=(./mvnw)
else
  maven=(mvn)
fi

# Where the plugin cleared the results when the build started, but its report goal didn't run after
# the last of them, because the build stopped at a failed test: run that goal now. Told by the
# summary, which only that goal writes; a test JVM writes report.md itself.
find . -path '*/target/verdict4j/results/.prepared' -not -path '*/node_modules/*' | sort > "$work/prepared"
while IFS= read -r prepared; do
  results=$(dirname "$prepared")
  module=${results%/target/verdict4j/results}
  summary="$module/target/verdict4j/summary.md"
  if [ ! -f "$summary" ] || [ -n "$(find "$results" \( -name '*.json' -o -name .prepared \) -newer "$summary" -print -quit)" ]; then
    echo "::group::verdict4j:report in $module, which the build didn't reach"
    "${maven[@]}" -B -N -f "$module/pom.xml" verdict4j:report < /dev/null \
      || echo "The report goal ended with an error; its report, if written, is used."
    echo "::endgroup::"
  fi
done < "$work/prepared"

# Not a module where the plugin ran but no comparison left a file, such as a multi-module build's
# parent or a module without comparisons: its report only says that nothing ran.
find . -path '*/target/verdict4j/report.md' -not -path '*/node_modules/*' | sort | while IFS= read -r report; do
  results="${report%report.md}results"
  if [ -d "$results" ] && [ -z "$(find "$results" -name '*.json' -print -quit)" ]; then
    continue
  fi
  echo "$report"
done > "$work/reports"
modules=$(grep -c . "$work/reports")

# Module paths come from the repository: shown as code, with no backtick to break out of it.
label() {
  local module=${1%/target/verdict4j/report.md}
  module=${module#./}
  printf '`%s`' "$(printf '%s' "${module:-.}" | tr '`' "'")"
}

# Every report, or every summary if the reports don't fit.
gather() {
  local kind=$1
  while IFS= read -r report; do
    local file=$report
    if [ "$kind" = summary ] && [ -f "${report%report.md}summary.md" ]; then
      file="${report%report.md}summary.md"
    fi
    if [ "$modules" -gt 1 ]; then
      printf '**Module %s**\n\n' "$(label "$report")"
    fi
    cat "$file"
    echo
  done < "$work/reports"
}

if [ "$modules" -eq 0 ]; then
  printf 'verdict4j found no report in target/verdict4j below `%s`: no comparison ran, or the build stopped before the tests.\n' \
    "$(pwd | tr '`' "'")" > "$work/full.md"
else
  gather report > "$work/full.md"
  if [ "$(wc -c < "$work/full.md")" -gt "$summary_limit" ]; then
    { echo "The full reports are too long for this page, so here are their summaries; each module's report is in its target/verdict4j/report.md."; gather summary; } > "$work/full.md"
  fi
fi
cat "$work/full.md" >> "$step_summary"

# What became of the comment, as the step's output: posted, updated, none or refused.
outcome() {
  echo "comment=$1" >> "${GITHUB_OUTPUT:-/dev/null}"
}
if [ "${VERDICT4J_COMMENT:-true}" != true ]; then
  outcome none
  exit 0
fi
pr=${VERDICT4J_PR:-}
if [ -z "$pr" ]; then
  echo "This run isn't for a pull request, so the report is in the job summary only."
  outcome none
  exit 0
fi
if ! command -v gh > /dev/null; then
  echo "::notice title=verdict4j::The GitHub CLI (gh) isn't on this runner, so there's no comment; the report is in the job summary."
  outcome none
  exit 0
fi
export GH_HOST="${GITHUB_SERVER_URL#*://}"

head=${VERDICT4J_HEAD_SHA:-${GITHUB_SHA:-}}
run="${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY}/actions/runs/${GITHUB_RUN_ID:-}"
header() {
  printf '%s\n### verdict4j\n\nFor %s. Every comparison in full is in [%s](%s).\n\n' \
    "$marker" "${head:0:7}" "the run's summary" "$run"
}
{
  header
  if [ "$modules" -eq 0 ]; then
    printf 'No report was found: no comparison ran, or the build stopped before the tests.\n'
  else
    gather summary
  fi
} > "$work/body.md"
if [ "$(wc -c < "$work/body.md")" -gt "$comment_limit" ]; then
  { header; printf 'The verdicts are too many for a comment.\n'; } > "$work/body.md"
fi

# A new comment only when something was compared, or stopped: a pull request that touches no
# prompt gets none. An earlier comment is always updated, so its verdicts never outlive a change.
find . -type d -path '*/target/verdict4j/results' -not -path '*/node_modules/*' > "$work/results"
ran=0
while IFS= read -r results; do
  found=$(grep -lE '"outcome": "(compared|stopped)"' "$results"/*.json 2> /dev/null | grep -c .)
  ran=$((ran + found))
done < "$work/results"
# Results files turned off: the reports are all there is to go by.
if [ ! -s "$work/results" ]; then
  ran=$modules
fi

# gh's output goes to a file: on an error it prints the response, and a workflow command such as
# the notice below must start its line to count.
couldnt() {
  echo "::notice title=verdict4j::Couldn't comment on the pull request ($(tr '\n' ' ' < "$work/err")). A pull request from a fork can't, and otherwise the job needs permissions: pull-requests: write. The report is in the job summary."
  outcome refused
  exit 0
}
# Ours: the marker, by a bot (the workflow's own token) or by the token's own user (a personal one,
# which can read its login; the workflow's token can't). Never a person's comment that quotes it.
login=$(gh api user --jq .login 2> /dev/null) || login=
existing=$(gh api --paginate "repos/$GITHUB_REPOSITORY/issues/$pr/comments" \
  --jq ".[] | select((.user.type == \"Bot\" or .user.login == \"$login\") and (.body | startswith(\"$marker\"))) | .id" \
  2> "$work/err") || couldnt
existing=$(printf '%s\n' "$existing" | head -n 1)
if [ -n "$existing" ]; then
  gh api -X PATCH "repos/$GITHUB_REPOSITORY/issues/comments/$existing" -F "body=@$work/body.md" > "$work/out" 2> "$work/err" \
    || couldnt
  echo "Updated the comment: ${GITHUB_SERVER_URL:-https://github.com}/$GITHUB_REPOSITORY/pull/$pr#issuecomment-$existing"
  outcome updated
elif [ "$ran" -gt 0 ]; then
  gh api "repos/$GITHUB_REPOSITORY/issues/$pr/comments" -F "body=@$work/body.md" --jq .html_url > "$work/out" 2> "$work/err" \
    || couldnt
  echo "Commented: $(cat "$work/out")"
  outcome posted
else
  echo "Nothing was compared and there's no earlier comment, so there's no comment."
  outcome none
fi
