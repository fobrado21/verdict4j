#!/usr/bin/env bash
# Tests for the two actions' scripts, on real git repositories and with stand-ins for gh and
# Maven. Run with: bash actions/test/run.sh
set -uo pipefail

actions=$(cd "$(dirname "$0")/.." && pwd)
failures=0
fail() {
  echo "FAIL: $*"
  failures=$((failures + 1))
}
contains() {
  grep -qF -- "$2" "$1" || fail "$1 doesn't contain: $2"$'\n'"--- it holds:"$'\n'"$(cat "$1")"
}
lacks() {
  if grep -qF -- "$2" "$1"; then fail "$1 contains: $2"; fi
}
equals() {
  [ "$1" = "$2" ] || fail "$3: expected '$2', got '$1'"
}

g() {
  git -c user.name=verdict4j -c user.email=test@example.com -c commit.gpgsign=false -c init.defaultBranch=main \
    -c core.autocrlf=false "$@"
}

# --- baseline ---------------------------------------------------------------------------------

# A repository whose pull request merge commit was made on main's first commit, after which main
# moved on: the prompt changed there, by someone else.
t=$(mktemp -d)
g init -q "$t/origin"
(
  cd "$t/origin" || exit 1
  g config uploadpack.allowAnySHA1InWant true
  printf 'Answer.\n' > prompt.txt && g add -A && g commit -q -m base
  g checkout -q -b feature && printf 'Code.\n' > code.txt && g add -A && g commit -q -m feature
  g checkout -q --detach main && g merge -q --no-ff --no-edit feature
  g update-ref refs/pull/1/merge HEAD
  g checkout -q main && printf 'Answer politely.\n' > prompt.txt && g commit -q -am "someone else's edit"
)
base1=$(g -C "$t/origin" rev-parse main~1)
base2=$(g -C "$t/origin" rev-parse main)
merge=$(g -C "$t/origin" rev-parse refs/pull/1/merge)

# As actions/checkout leaves a pull request: one commit deep, the merge commit checked out.
g clone -q --depth 1 --no-checkout "file://$t/origin" "$t/work" 2> /dev/null
g -C "$t/work" fetch -q --depth 1 origin "+$merge:refs/remotes/pull/1/merge"
g -C "$t/work" checkout -q --detach "$merge"

pr() {
  GITHUB_REF=refs/pull/1/merge GITHUB_BASE_REF=main GITHUB_SHA=$merge "$@"
}
out=$(cd "$t/work" && GITHUB_OUTPUT="$t/output" VERDICT4J_BASE=main pr bash "$actions/baseline/baseline.sh")
contains "$t/output" "ref=origin/main"
equals "$(g -C "$t/work" rev-parse origin/main)" "$base1" "origin/main after the merge commit"
equals "$(g -C "$t/work" merge-base HEAD origin/main)" "$base1" "the merge base, which verdict4j takes the files from"
equals "$(g -C "$t/work" show origin/main:prompt.txt)" "Answer." "the prompt at the base"

# Something else checked out: the branch as it is now, with a warning in a shallow clone.
out=$(cd "$t/work" && GITHUB_OUTPUT="$t/output2" GITHUB_SHA=0000 VERDICT4J_BASE=main bash "$actions/baseline/baseline.sh")
equals "$(g -C "$t/work" rev-parse origin/main)" "$base2" "origin/main when HEAD isn't the merge commit"
[[ "$out" == *"::warning title=verdict4j::HEAD isn't the pull request's merge commit"* ]] || fail "no warning: $out"

# A pushed branch whose tip merged another in has two parents too, but the first is the branch's
# own previous commit: never the baseline.
(cd "$t/work" && GITHUB_OUTPUT="$t/output2" GITHUB_REF=refs/heads/feature GITHUB_SHA=$merge VERDICT4J_BASE=main \
  bash "$actions/baseline/baseline.sh" > /dev/null)
equals "$(g -C "$t/work" rev-parse origin/main)" "$base2" "origin/main on a push of a merge commit"

# A base other than the pull request's: that branch as it is now.
(cd "$t/work" && GITHUB_OUTPUT="$t/output2" VERDICT4J_BASE=main GITHUB_BASE_REF=release GITHUB_REF=refs/pull/1/merge \
  GITHUB_SHA=$merge bash "$actions/baseline/baseline.sh" > /dev/null)
equals "$(g -C "$t/work" rev-parse origin/main)" "$base2" "origin/main when it isn't the pull request's base"

out=$(cd "$t/work" && GITHUB_OUTPUT="$t/output3" VERDICT4J_BASE= bash "$actions/baseline/baseline.sh")
equals "$(cat "$t/output3")" "ref=" "the ref when not a pull request"

if (cd "$t/work" && GITHUB_OUTPUT="$t/output4" VERDICT4J_BASE='-x' bash "$actions/baseline/baseline.sh" > /dev/null); then
  fail "a base that isn't a branch name was taken"
fi
rm -rf "$t"

# --- report -----------------------------------------------------------------------------------

t=$(mktemp -d)
mkdir -p "$t/bin" "$t/gh"
cat > "$t/bin/gh" << 'EOF'
#!/usr/bin/env bash
# A stand-in for gh: logs each call and keeps the body it was sent.
echo "gh $*" >> "$FAKE_GH/calls"
for arg in "$@"; do
  case "$arg" in body=@*) cp "${arg#body=@}" "$FAKE_GH/body.md" ;; esac
done
if [ -f "$FAKE_GH/fail" ]; then
  # As gh does: the response on stdout, the error on stderr.
  printf '{"message":"Resource not accessible by integration","status":"403"}'
  echo "gh: Resource not accessible by integration (HTTP 403)" >&2
  exit 1
fi
case "$*" in
  "api user --jq .login")
    # The workflow's token can't read its user; a personal one can.
    if [ -f "$FAKE_GH/login" ]; then cat "$FAKE_GH/login"; else exit 1; fi ;;
  *--paginate*) cat "$FAKE_GH/existing" 2> /dev/null || true ;;
  *PATCH*) ;;
  *) echo "https://github.com/o/r/pull/7#issuecomment-99" ;;
esac
EOF
cat > "$t/bin/mvn" << 'EOF'
#!/usr/bin/env bash
# A stand-in for Maven: the report goal rewrites the module's report.
echo "mvn $*" >> "$FAKE_GH/maven"
while [ $# -gt 0 ]; do
  if [ "$1" = -f ]; then
    module=$(dirname "$2")
    printf '# verdict4j report\n\nREGENERATED %s\n' "$module" > "$module/target/verdict4j/report.md"
    printf 'SUMMARY REGENERATED %s\n' "$module" > "$module/target/verdict4j/summary.md"
  fi
  shift
done
EOF
chmod +x "$t/bin/gh" "$t/bin/mvn"

# A module's verdict4j output, as the plugin leaves it: results older than the report.
module() {
  local dir="$t/project/$1"
  mkdir -p "$dir/target/verdict4j/results"
  touch -d '2026-01-01 00:00:00' "$dir/target/verdict4j/results/.prepared"
  printf '{\n  "format": 1,\n  "outcome": "%s"\n}\n' "$2" > "$dir/target/verdict4j/results/T.m-0123456789ab.json"
  touch -d '2026-01-01 00:00:00' "$dir/target/verdict4j/results/T.m-0123456789ab.json"
  printf '# verdict4j report\n\nREPORT %s\n' "$1" > "$dir/target/verdict4j/report.md"
  printf 'SUMMARY %s\n' "$1" > "$dir/target/verdict4j/summary.md"
}
report() {
  : > "$t/summary.md"
  : > "$t/output"
  (cd "$t/project" && PATH="$t/bin:$PATH" FAKE_GH="$t/gh" GITHUB_STEP_SUMMARY="$t/summary.md" GITHUB_OUTPUT="$t/output" \
    GITHUB_REPOSITORY=o/r GITHUB_RUN_ID=5 GITHUB_SERVER_URL=https://github.com VERDICT4J_MAVEN=mvn \
    VERDICT4J_PR=${PR-7} VERDICT4J_HEAD_SHA=abcdef1234 VERDICT4J_COMMENT=${COMMENT:-true} \
    VERDICT4J_KEY=${KEY:-verdict4j} bash "$actions/report/report.sh") > "$t/log" 2>&1
  equals "$?" 0 "the report script's exit code (log: $(cat "$t/log"))"
}
reset() {
  rm -rf "$t/project" "$t/gh"
  mkdir -p "$t/project" "$t/gh"
}

# A comparison ran: the full report in the job summary, the summary in a new comment.
reset
module app compared
report
contains "$t/summary.md" "REPORT app"
contains "$t/gh/body.md" "<!-- verdict4j:verdict4j -->"
contains "$t/gh/body.md" "For abcdef1. Every comparison in full is in [the run's summary](https://github.com/o/r/actions/runs/5)."
# A blank line before the table, so it's one in every Markdown renderer.
grep -qzF $'summary](https://github.com/o/r/actions/runs/5).\n\nSUMMARY app' "$t/gh/body.md" || fail "no blank line after the header"
contains "$t/log" "Commented: https://github.com/o/r/pull/7#issuecomment-99"
contains "$t/gh/body.md" "SUMMARY app"
lacks "$t/gh/body.md" "REPORT app"
contains "$t/gh/calls" "gh api repos/o/r/issues/7/comments -F body=@"
lacks "$t/gh/calls" "PATCH"
[ ! -f "$t/gh/maven" ] || fail "Maven ran though the report was up to date"
contains "$t/output" "comment=posted"

# An earlier comment of ours: updated in place.
reset
module app compared
printf '41\n' > "$t/gh/existing"
report
contains "$t/gh/calls" "gh api -X PATCH repos/o/r/issues/comments/41 -F body=@"
lacks "$t/gh/calls" "gh api repos/o/r/issues/7/comments -F"
contains "$t/output" "comment=updated"

# The search looks for this key's marker among comments by a bot, or by the token's own user when
# it can say who that is (a personal token).
contains "$t/gh/calls" 'select((.user.type == "Bot" or .user.login == "") and (.body | startswith("<!-- verdict4j:verdict4j -->")))'
printf 'someone\n' > "$t/gh/login"
report
contains "$t/gh/calls" '.user.login == "someone"'

# Everything skipped: no new comment, so a pull request that touches no prompt gets none...
reset
module app skipped
report
lacks "$t/gh/calls" "-F body=@"
contains "$t/log" "Nothing was compared and there's no earlier comment"
contains "$t/output" "comment=none"

# ...but an earlier comment is updated, so its verdicts don't outlive the change they were about.
printf '41\n' > "$t/gh/existing"
report
contains "$t/gh/calls" "PATCH repos/o/r/issues/comments/41"

# A stopped comparison counts as something to say.
reset
module app stopped
report
contains "$t/gh/calls" "gh api repos/o/r/issues/7/comments -F body=@"

# A fork's token, or no pull-requests permission: a notice, and the job goes on.
reset
module app compared
touch "$t/gh/fail"
report
grep -q "^::notice title=verdict4j::Couldn't comment on the pull request (gh: Resource not accessible by integration (HTTP 403)" "$t/log" \
  || fail "no notice at the start of a line: $(cat "$t/log")"
contains "$t/output" "comment=refused"
contains "$t/summary.md" "REPORT app"

# Not a pull request, or comments off: the job summary only.
reset
module app compared
PR= report
[ ! -f "$t/gh/calls" ] || fail "gh ran outside a pull request"
contains "$t/summary.md" "REPORT app"
COMMENT=false report
[ ! -f "$t/gh/calls" ] || fail "gh ran with comments off"

# The build stopped at a failed test, so the plugin wrote no summary; only the test JVM's own
# report is there: the report goal runs.
reset
module app compared
rm "$t/project/app/target/verdict4j/summary.md"
report
contains "$t/gh/maven" "mvn -B -N -f ./app/pom.xml verdict4j:report"
contains "$t/summary.md" "REGENERATED ./app"
contains "$t/gh/body.md" "SUMMARY REGENERATED ./app"

# A summary older than a results file, or than the marker of the build's start, is an earlier
# build's: the goal runs too.
reset
module app compared
touch -d '2025-01-01 00:00:00' "$t/project/app/target/verdict4j/summary.md"
report
contains "$t/gh/maven" "mvn -B -N -f ./app/pom.xml verdict4j:report"

# Several modules: each named, in path order.
reset
module web compared
module app skipped
report
contains "$t/summary.md" '**Module `app`**'
contains "$t/gh/body.md" '**Module `web`**'
[ "$(grep -n 'Module' "$t/gh/body.md" | head -n 1 | grep -c app)" = 1 ] || fail "modules out of order"

# A multi-module build with the plugin in the parent: the parent and a module without comparisons
# have reports that say nothing ran, and are left out.
reset
module app compared
for empty in . lib; do
  mkdir -p "$t/project/$empty/target/verdict4j/results"
  touch -d '2026-01-01 00:00:00' "$t/project/$empty/target/verdict4j/results/.prepared"
  printf '# verdict4j report\n\nNo comparisons ran.\n' > "$t/project/$empty/target/verdict4j/report.md"
  printf 'No comparisons ran.\n' > "$t/project/$empty/target/verdict4j/summary.md"
done
report
lacks "$t/summary.md" "No comparisons ran."
lacks "$t/gh/body.md" "Module"
contains "$t/gh/body.md" "SUMMARY app"

# Too long for a comment: a short one pointing at the run.
reset
module app compared
head -c 70000 /dev/zero | tr '\0' 'x' >> "$t/project/app/target/verdict4j/summary.md"
report
contains "$t/gh/body.md" "The verdicts are too many for a comment."
[ "$(wc -c < "$t/gh/body.md")" -lt 1000 ] || fail "the short comment is long"

# Another key: another comment.
reset
module app compared
KEY='jdk 17"' report
contains "$t/gh/body.md" "<!-- verdict4j:jdk_17_ -->"

# No report at all: said so in the job summary.
reset
report
contains "$t/summary.md" "verdict4j found no report in target/verdict4j below"
lacks "$t/gh/calls" "-F body=@"

rm -rf "$t"
if [ "$failures" -gt 0 ]; then
  echo "$failures failed"
  exit 1
fi
echo "All passed"
