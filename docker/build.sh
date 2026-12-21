#!/bin/sh
# Builds the jmush image: docker/build.sh [--push] [<tag>]
# The image is $JMUSH_IMAGE (default jmush, e.g. registry.gitlab.com/unchuckable/jmush); the tag
# defaults to the git commit (with -dirty for uncommitted changes), and "latest" is set too.
# --push pushes both tags.
set -eu
cd "$(dirname "$0")/.."
push=
if [ "${1:-}" = --push ]; then
  push=yes
  shift
fi
image=${JMUSH_IMAGE:-jmush}
tag=${1:-$(git rev-parse --short HEAD)$(git diff --quiet HEAD || echo -dirty)}
docker build -t "$image:$tag" -t "$image:latest" .
if [ -n "$push" ]; then
  docker push "$image:$tag"
  docker push "$image:latest"
fi
echo "built $image:$tag"
