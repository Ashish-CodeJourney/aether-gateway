#!/bin/sh
# Packages the aether CLI for a release: aether-cli-<version>.tar.gz
# (bin/aether, lib/aether-cli.jar, LICENSE, README) and its .sha256 file.
# Run from the repository root after ./gradlew :gateway-cli:fatJar.
set -eu

version="$1"
out="$2"
name="aether-cli-$version"
stage=$(mktemp -d)

mkdir -p "$stage/$name/bin" "$stage/$name/lib" "$out"
cp aether-gateway/gateway-cli/bin/aether "$stage/$name/bin/aether"
chmod 755 "$stage/$name/bin/aether"
cp aether-gateway/gateway-cli/build/libs/aether-cli.jar "$stage/$name/lib/aether-cli.jar"
cp LICENSE "$stage/$name/LICENSE"
cat > "$stage/$name/README" <<README
aether $version: command-line client for the Aether Gateway admin API.

Requires Java 25.0.3 or newer (java on PATH, or JAVA_HOME set).
Put bin/ on your PATH, or link bin/aether into a directory that is:

  ln -s "\$PWD/bin/aether" ~/.local/bin/aether
  aether --help

Documentation: docs/cli.md in the repository.
README

tar -C "$stage" -czf "$out/$name.tar.gz" "$name"
(cd "$out" && sha256sum "$name.tar.gz" > "$name.tar.gz.sha256")
rm -rf "$stage"
