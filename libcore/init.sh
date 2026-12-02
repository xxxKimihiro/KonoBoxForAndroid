#!/bin/bash

chmod -R 777 .build 2>/dev/null
rm -rf .build 2>/dev/null

if [ -z "$GOPATH" ]; then
    GOPATH=$(go env GOPATH)
fi

GOMOBILE_SRC="$(cd "$(dirname "$0")/../packages/gomobile" && pwd)"
if [ ! -d "$GOMOBILE_SRC/cmd/gomobile" ] || [ ! -d "$GOMOBILE_SRC/cmd/gobind" ]; then
    echo "missing packages/gomobile (expected $GOMOBILE_SRC)" >&2
    exit 1
fi

# Install gomobile from the in-repo Matsuri fork
if [ ! -f "$GOPATH/bin/gomobile-matsuri" ]; then
    pushd "$GOMOBILE_SRC/cmd/gomobile"
    go install -v
    popd
    pushd "$GOMOBILE_SRC/cmd/gobind"
    go install -v
    popd
    mv "$GOPATH/bin/gomobile" "$GOPATH/bin/gomobile-matsuri"
    mv "$GOPATH/bin/gobind" "$GOPATH/bin/gobind-matsuri"
fi

GOBIND=gobind-matsuri gomobile-matsuri init
