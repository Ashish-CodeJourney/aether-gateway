#!/usr/bin/env bash
# Runs every Python integration example against the gateway at
# $AETHER_BASE_URL with $AETHER_API_KEY. Each one exits non-zero unless the
# echo route answers.
set -euo pipefail
cd "$(dirname "$0")"
for example in langchain_example.py llamaindex_example.py anthropic_sdk_example.py; do
  python "$example"
done
