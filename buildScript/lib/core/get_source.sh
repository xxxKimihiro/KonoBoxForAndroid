#!/bin/bash
set -e

source "buildScript/init/env.sh"
ENV_NB4A=1
source "buildScript/lib/core/get_source_env.sh"

missing=0
for dir in packages/sing-box packages/libneko packages/gomobile; do
  if [ ! -d "$dir" ]; then
    echo "missing $dir (expected in-repo sources, not a sibling clone)" >&2
    missing=1
  fi
done
if [ "$missing" -ne 0 ]; then
  exit 1
fi

echo "using packages/sing-box (pin $COMMIT_SING_BOX)"
echo "using packages/libneko (pin $COMMIT_LIBNEKO)"
echo "using packages/gomobile (pin $COMMIT_GOMOBILE)"
