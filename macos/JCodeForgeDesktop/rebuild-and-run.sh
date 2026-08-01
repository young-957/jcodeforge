#!/usr/bin/env bash
# One-shot: rebuild the Java Bridge JAR, repackage JCodeForgeDesktop.app,
# install it to ~/Applications, and launch it. Run this after any Swift or Java
# change so the user's launchable .app stays current.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$DIR/../.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
MVN="${MVN:-/opt/homebrew/bin/mvn}"

echo "[rebuild] stopping any running instance"
pkill -TERM -f "JCodeForgeDesktop" 2>/dev/null || true
pkill -TERM -f "dev.jcodeforge.bridge.BridgeHost" 2>/dev/null || true
for _ in {1..20}; do
    if ! pgrep -f "JCodeForgeDesktop|dev.jcodeforge.bridge.BridgeHost" >/dev/null; then
        break
    fi
    sleep 0.1
done
pkill -KILL -f "JCodeForgeDesktop" 2>/dev/null || true
pkill -KILL -f "dev.jcodeforge.bridge.BridgeHost" 2>/dev/null || true

echo "[rebuild] Java Bridge JAR (Java 21)"
# The workspace may live in a macOS File Provider directory. Incremental Maven
# output can then accumulate conflict copies such as `BridgeHost 2.class`, and
# the shade plugin will faithfully package that stale bytecode. Always clean
# the generated target tree before assembling a distributable app bundle.
( cd "$REPO_ROOT" && "$MVN" -q clean -DskipTests package )

echo "[rebuild] Swift .app bundle"
APP_OUTPUT_DIR="$(mktemp -d "${TMPDIR:-/tmp}/jcodeforge-app.XXXXXX")"
trap 'rm -rf "$APP_OUTPUT_DIR"' EXIT
JCODEFORGE_APP_OUTPUT_DIR="$APP_OUTPUT_DIR" "$DIR/build-app.sh"
BUILT_APP="$APP_OUTPUT_DIR/JCodeForgeDesktop.app"

echo "[rebuild] install to ~/Applications"
INSTALL_ROOT="$HOME/Applications"
INSTALLED_APP="$INSTALL_ROOT/JCodeForgeDesktop.app"
STAGED_APP="$INSTALL_ROOT/.JCodeForgeDesktop.installing.app"
PREVIOUS_APP="$INSTALL_ROOT/.JCodeForgeDesktop.previous.app"
mkdir -p "$INSTALL_ROOT"
rm -rf "$STAGED_APP" "$PREVIOUS_APP"
cp -R "$BUILT_APP" "$STAGED_APP"
xattr -cr "$STAGED_APP" 2>/dev/null || true
xattr -d com.apple.FinderInfo "$STAGED_APP" 2>/dev/null || true
xattr -d 'com.apple.fileprovider.fpfs#P' "$STAGED_APP" 2>/dev/null || true
# Preserve build-app.sh's stable Apple Development signature. Re-signing ad-hoc
# here would change the designated requirement and reintroduce Keychain prompts.
codesign --verify --deep --strict "$STAGED_APP"
if [[ -d "$INSTALLED_APP" ]]; then
    mv "$INSTALLED_APP" "$PREVIOUS_APP"
fi
mv "$STAGED_APP" "$INSTALLED_APP"
rm -rf "$PREVIOUS_APP"

echo "[rebuild] launch"
open "$INSTALLED_APP"
echo "[rebuild] done - app is running from ~/Applications/JCodeForgeDesktop.app"
