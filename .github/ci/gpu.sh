#!/usr/bin/env bash
set -euo pipefail
export JAVA_HOME="$JAVA_HOME_25_X64"
export PATH="$JAVA_HOME/bin:$PATH"
chmod +x gradlew
xvfb-run -a ./gradlew --no-daemon :26.3:fabric:runClientGameTest -PsodiumProfile=stable
