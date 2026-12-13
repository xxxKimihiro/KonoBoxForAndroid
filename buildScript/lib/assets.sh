#!/bin/bash

set -e

DIR=app/src/main/assets/sing-box
rm -rf $DIR
mkdir -p $DIR
cd $DIR

get_latest_release() {
  local tag=""
  # Resolve via web redirect first to avoid unauthenticated GitHub REST API rate limits on CI runners.
  tag=$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/$1/releases/latest" |
    sed -nE 's#.*/releases/tag/([^/?]+).*#\1#p' || true)
  if [ -z "$tag" ]; then
    local auth_header=()
    if [ -n "${GITHUB_TOKEN:-}" ]; then
      auth_header=(-H "Authorization: Bearer ${GITHUB_TOKEN}")
    fi
    tag=$(curl -fsSL "${auth_header[@]}" "https://api.github.com/repos/$1/releases/latest" |
      grep '"tag_name":' |
      sed -E 's/.*"([^"]+)".*/\1/' || true)
  fi
  if [ -z "$tag" ]; then
    echo "Failed to resolve latest release tag for $1" >&2
    return 1
  fi
  echo "$tag"
}

####
VERSION_GEOIP=`get_latest_release "SagerNet/sing-geoip"`
echo VERSION_GEOIP=$VERSION_GEOIP
echo -n $VERSION_GEOIP > geoip.version.txt
curl -fLSsO https://github.com/SagerNet/sing-geoip/releases/download/$VERSION_GEOIP/geoip.db
xz -9 geoip.db

####
VERSION_GEOSITE=`get_latest_release "SagerNet/sing-geosite"`
echo VERSION_GEOSITE=$VERSION_GEOSITE
echo -n $VERSION_GEOSITE > geosite.version.txt
curl -fLSsO https://github.com/SagerNet/sing-geosite/releases/download/$VERSION_GEOSITE/geosite.db
xz -9 geosite.db
