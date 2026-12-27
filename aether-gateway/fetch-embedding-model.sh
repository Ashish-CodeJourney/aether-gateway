#!/bin/sh
# Fetches the semantic cache's embedding model into a directory: the files
# pinned in embedding-model.lock, each checked against its SHA-256. A file
# that does not match is deleted and the script stops with status 2; it is
# never retried. The image build runs this script, and so can anyone who
# ships the files themselves (docs/guides/production.md, "The embedding
# model"). POSIX sh; needs curl or wget, and sha256sum or shasum.
#
#   fetch-embedding-model.sh <directory>
#
#   EMBEDDING_MODEL_MIRROR  download <mirror>/<name> instead of each file's
#                           pinned source; the checksums still apply
#   EMBEDDING_MODEL_LOCK    the lock file (default: next to this script)
#   EMBEDDING_MODEL_ATTEMPTS  tries per file when the source cannot be
#                           reached (default 4, waiting 2s, 4s, 8s)
#
# Point the gateway at the result with AETHER_CACHE_EMBEDDING_MODEL_DIR,
# or serve the directory over HTTP and set
# AETHER_CACHE_EMBEDDING_MIRROR_URL. Files already in the directory that
# verify are kept, so a second run downloads nothing.

set -eu

if [ "$#" -ne 1 ]; then
    echo "usage: $0 <directory>" >&2
    exit 64
fi

directory=$1
lock=${EMBEDDING_MODEL_LOCK:-$(dirname "$0")/embedding-model.lock}
mirror=${EMBEDDING_MODEL_MIRROR:-}
attempts=${EMBEDDING_MODEL_ATTEMPTS:-4}

if [ ! -r "$lock" ]; then
    echo "cannot read the lock file $lock" >&2
    exit 66
fi

sha256_of() {
    if command -v sha256sum > /dev/null 2>&1; then
        sha256sum "$1" | cut -d ' ' -f 1
    else
        shasum -a 256 "$1" | cut -d ' ' -f 1
    fi
}

download_once() {
    if command -v curl > /dev/null 2>&1; then
        curl --fail --silent --show-error --location --connect-timeout 20 \
            --speed-limit 1024 --speed-time 60 --max-filesize "$3" --output "$2" "$1"
    else
        wget -q -T 30 -O "$2" "$1"
    fi
}

# Transport failures only, a stalled transfer included: a file that
# arrives is judged by its checksum, and one longer than its pinned size
# (curl's status 63) is not asked for again.
download() {
    attempt=1
    delay=2
    until download_once "$1" "$2" "$3"; do
        status=$?
        if [ "$status" -eq 63 ]; then
            return 63
        fi
        if [ "$attempt" -ge "$attempts" ]; then
            echo "could not download $1 after $attempt attempts" >&2
            return 1
        fi
        echo "download of $1 failed, retrying in ${delay}s" >&2
        sleep "$delay"
        attempt=$((attempt + 1))
        delay=$((delay * 2))
    done
}

mkdir -p "$directory"

while read -r sha256 size name source; do
    case "$sha256" in
        '' | '#'*) continue ;;
    esac
    target=$directory/$name
    if [ -f "$target" ] && [ "$(sha256_of "$target")" = "$sha256" ]; then
        echo "$name: already in $directory, verified"
        continue
    fi
    if [ -n "$mirror" ]; then
        source=${mirror%/}/$name
    fi
    partial=$target.part
    if download "$source" "$partial" "$size"; then
        :
    else
        status=$?
        rm -f "$partial"
        if [ "$status" -eq 63 ]; then
            echo "REFUSED $name from $source: it is longer than the $size bytes embedding-model.lock pins." >&2
            exit 2
        fi
        exit 1
    fi
    actual=$(sha256_of "$partial")
    if [ "$actual" != "$sha256" ]; then
        rm -f "$partial"
        echo "REFUSED $name from $source: its SHA-256 is $actual, expected $sha256." >&2
        echo "It is not the file embedding-model.lock pins. Nothing was kept." >&2
        exit 2
    fi
    mv "$partial" "$target"
    echo "$name: downloaded from $source, verified"
done < "$lock"
