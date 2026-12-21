#!/usr/bin/env bash
set -euo pipefail
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.java.home="$JAVA_HOME" :26.3:fabric:test :26.3:fabric:jar :26.2:fabric:test
