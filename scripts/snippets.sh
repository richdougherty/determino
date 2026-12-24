#!/bin/sh
# Copies the docs' snippets from the code they name (<!-- snippet: PATH#NAME --> before a block; DocSnippetsTest).
# Run it after changing an example's code, then read the docs' diff: the prose around a block may need changing too.
set -e
cd "$(dirname "$0")/.."
mvn -q test -pl determino-core -Dtest=DocSnippetsTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Ddetermino.internal.snippets.write=true "$@"
git diff --stat -- '*.md'
