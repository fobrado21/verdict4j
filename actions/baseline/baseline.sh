#!/usr/bin/env bash
# Points origin/<base> at the commit a pull request's prompts should be compared with, and writes
# the ref to $GITHUB_OUTPUT. See action.yml.
set -euo pipefail

base="${VERDICT4J_BASE:-}"
if [ -z "$base" ]; then
  echo "::notice title=verdict4j::This run isn't for a pull request, so there's no base branch to compare with."
  echo "ref=" >> "$GITHUB_OUTPUT"
  exit 0
fi
if ! git check-ref-format --branch "$base" > /dev/null 2>&1; then
  echo "::error title=verdict4j::\"$base\" isn't a branch name."
  exit 1
fi

ref="origin/$base"
head=$(git rev-parse HEAD)
parents=$(git cat-file -p HEAD | sed -n 's/^parent //p')
shallow=$(git rev-parse --is-shallow-repository)
echo "HEAD is $head, with parents: $(printf '%s ' $parents)(the event names $base at ${VERDICT4J_BASE_SHA:-no commit})."

# Only a pull request's own merge commit: a pushed branch whose tip merged main in has two parents
# too, and its first is that branch's own previous commit.
merge_commit=false
case "${GITHUB_REF:-}" in
  refs/pull/*/merge)
    if [ "$head" = "${GITHUB_SHA:-}" ] && [ "$base" = "${GITHUB_BASE_REF:-}" ] \
        && [ "$(printf '%s\n' "$parents" | grep -c .)" = 2 ]; then
      merge_commit=true
    fi
    ;;
esac

if [ "$merge_commit" = true ]; then
  # The merge commit GitHub made for the pull request. Its first parent is the base branch as it
  # was then: the branch may have moved on since, and a prompt edited there after would count
  # as this pull request's change, reversed. Fetched two levels deep, so git can also find that
  # parent as the merge base, the commit verdict4j takes the files from.
  first=$(printf '%s\n' "$parents" | head -n 1)
  if [ "$shallow" = true ]; then
    git fetch --no-tags --quiet --depth=2 origin "$head"
  fi
  git update-ref "refs/remotes/$ref" "$first"
  echo "$ref is the merge commit's first parent, $first."
else
  # Something other than the merge commit is checked out: compare with the branch as it is now.
  git fetch --no-tags --quiet --depth=1 origin "+refs/heads/$base:refs/remotes/$ref"
  if [ "$shallow" = true ]; then
    echo "::warning title=verdict4j::HEAD isn't the pull request's merge commit, so $ref is the base branch's latest commit, and this clone is too shallow to find where your branch left it: changes made on $base since would count as yours, reversed. Check out the default merge commit, or fetch with fetch-depth: 0."
  fi
  echo "$ref is $(git rev-parse "$ref"), the base branch now."
fi
echo "ref=$ref" >> "$GITHUB_OUTPUT"
