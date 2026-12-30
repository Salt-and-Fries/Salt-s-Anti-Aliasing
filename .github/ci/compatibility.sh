#!/usr/bin/env bash
set -euo pipefail
exec bash .github/ci/client.sh -PsodiumProfile=stable
