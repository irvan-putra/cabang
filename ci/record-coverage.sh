#!/bin/sh
# Record this run's coverage point in coverage-history.json and push it, without losing to a
# second writer of the same file.
#
#     ci/record-coverage.sh python3 "$RUNNER_TEMP/coverage_point.py" --jacoco path/to/jacocoTestReport.xml
#
# Two runs can write this one file at the same moment, so one of them usually loses. Retrying on
# the same commit cannot recover: that commit's parent is the old head, so every later push from
# it is rejected again and the run's point is silently dropped. Each retry here moves the branch
# onto the remote's head properly - a hard reset, so the tree is the remote's and not this
# checkout's - and then re-applies this run's point to that tree. The appender is idempotent on
# the run id, so a retry after a push that did land records nothing a second time.
#
# A retry belongs only to a failure that can come out differently the second time. A push with no
# usable credential cannot: it fails once, and the loop below says so instead of dressing it up as
# contention on main (issue #23).
#
# Exits non-zero when no attempt could push: a run whose point never reached the history must not
# look green.
#
#     COVERAGE_ATTEMPTS=5   how many pushes to try (default 5)
#     COVERAGE_REMOTE=origin, COVERAGE_BRANCH=main   where the history lives
#     GITHUB_TOKEN          the credential the push uses when the checkout kept none
set -eu

[ "$#" -gt 0 ] || {
    echo "usage: ci/record-coverage.sh <appender> [args...]" >&2
    exit 2
}

remote=${COVERAGE_REMOTE:-origin}
branch=${COVERAGE_BRANCH:-main}
history=coverage-history.json
attempts=${COVERAGE_ATTEMPTS:-5}

git config user.name irvan-putra
git config user.email irvan.putra@gmail.com

# The credential.
#
# Every checkout in this repository sets persist-credentials: false, so git starts with no
# credential at all and a bare push asks for a username nobody is there to type. The token in
# GITHUB_TOKEN becomes an http header for github.com and nothing else: it is not written into the
# remote URL, and no credential store is touched. That keeps the checkout's choice intact.
#
# It also has a second effect worth keeping: a push made with GITHUB_TOKEN starts no workflow run,
# so the record commit cannot set the history growing itself.
if [ -n "${GITHUB_TOKEN:-}" ]; then
    token=$(printf 'x-access-token:%s' "$GITHUB_TOKEN" | base64 | tr -d '\n')
    git config --local --replace-all "http.https://github.com/.extraheader" "AUTHORIZATION: basic $token"
fi

# A record commit may touch the history file and nothing else. The retry below once committed a
# tree built from an older checkout, which deleted every file the branch had gained since that
# checkout - sapa and bidik lost test files to it on 27 December 2026. This refuses that commit
# instead of pushing it.
only_history() {
    other=$(git show --name-only --format='' HEAD | awk -v h="$history" 'NF && $0 != h { print; exit }')
    if [ -n "$other" ]; then
        echo "refusing to record: this commit would change $other as well as $history" >&2
        exit 1
    fi
}

# A push that failed because git had no credential it could use, or because the credential was
# refused. Neither improves on a second attempt.
no_credential() {
    case $1 in
        *"could not read Username"*) return 0 ;;
        *"terminal prompts disabled"*) return 0 ;;
        *"Authentication failed"*) return 0 ;;
        *"Invalid username or password"*) return 0 ;;
        *"Bad credentials"*) return 0 ;;
        *"Permission to"*"denied"*) return 0 ;;
        *"The requested URL returned error: 403"*) return 0 ;;
    esac
    return 1
}

attempt=1
while :; do
    "$@"
    git add "$history"
    if git diff --cached --quiet; then
        echo "this run is already recorded"
        exit 0
    fi
    git commit -q -m "chore: record this run's coverage"
    only_history
    if push_output=$(git push "$remote" "HEAD:$branch" 2>&1); then
        echo "pushed this run's coverage record (attempt $attempt)"
        exit 0
    fi
    printf '%s\n' "$push_output" >&2
    if no_credential "$push_output"; then
        echo "no coverage point was recorded: the push had no usable credential, and a retry cannot give it one" >&2
        exit 1
    fi
    if [ "$attempt" -ge "$attempts" ]; then
        echo "no coverage point was recorded: main moved under every attempt, $attempt of $attempts rejected" >&2
        exit 1
    fi
    git fetch -q "$remote" "$branch"
    git reset -q --hard "$remote/$branch"
    attempt=$((attempt + 1))
done
