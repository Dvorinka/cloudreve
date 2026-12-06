#!/bin/bash
set -e
# KERN release runners cap the job at 6g; an 8g heap lets vite get
# SIGKILLed mid-build. 4g leaves headroom for esbuild and shell overhead.
export NODE_OPTIONS="--max-old-space-size=4096"
export SWC_NATIVE_BINDING_CACHE="/tmp"

# This script is used to build the assets for the application.
cd frontend
rm -rf build
yarn install --network-timeout 1000000
yarn version --new-version "${1:-0.0.0-dev}" --no-git-tag-version
yarn run build

# Copy the build files to the application directory.
# The embed expects an "assets/build/" prefix inside the zip — stage it under that name.
cd ../
mkdir -p assets
rm -rf assets/build
cp -r frontend/build assets/build
zip -r - assets/build >assets.zip
rm -rf assets
mv assets.zip application/statics

# `yarn version` rewrites the tracked manifest; restore it so GoReleaser's
# dirty-tree check passes.
git checkout -- frontend/package.json