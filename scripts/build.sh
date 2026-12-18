#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME}"
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" 'platforms;android-37.0' 'build-tools;36.0.0'
fi
./gradlew --no-daemon --max-workers=2 --console=plain :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
python3 scripts/verify-module.py app/build/outputs/apk/release/app-release-unsigned.apk
