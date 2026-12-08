#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
./qa/run-host-contracts.sh :app:verifyHomeParity
python3 qa/check-mix-content.py
