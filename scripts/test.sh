#!/bin/sh
# Everything that runs without a device. Run before every commit.
set -eu
cd "$(dirname "$0")/.."
python3 -I scripts/check_repo.py
python3 -I scripts/test_check_repo.py
python3 -I scripts/natives/test_verify.py
python3 -I scripts/test_release.py
scripts/gradle.sh :core:kit:test :runtime:glfw-shim:test testDebugUnitTest verifyRoborazziDebug lintDebug assembleDebug "$@"
