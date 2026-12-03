#!/usr/bin/env bash
# Install pinned Android SDK packages on a hosted runner, retrying a corrupt or interrupted
# download (DistillPod #281). sdkmanager exits nonzero when a package archive cannot be read.
# Copied from DistillPod's scripts/sdk-install.sh at commit
# 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only).
set -euo pipefail
(( $# > 0 )) || { echo 'Name the Android SDK packages to install' >&2; exit 2; }
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
attempts=3
for (( attempt = 1; ; attempt++ )); do
    if sdkmanager --install "$@"; then
        exit 0
    fi
    if (( attempt >= attempts )); then
        echo "Android SDK installation failed after $attempt attempts" >&2
        exit 1
    fi
    echo "Android SDK installation attempt $attempt failed; discarding partial downloads before retrying" >&2
    rm -rf "${ANDROID_HOME:?}/.temp" "${ANDROID_HOME:?}/.downloadIntermediates"
    sleep $(( attempt * 15 ))
done
