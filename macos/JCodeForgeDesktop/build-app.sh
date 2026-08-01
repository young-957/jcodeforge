#!/usr/bin/env bash
# Assembles a launchable JCodeForgeDesktop.app from the SwiftPM build output,
# bundling the Java Bridge JAR into Resources so the app is self-contained.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$DIR/../.." && pwd)"
JAR_NAME="jcodeforge-0.1.0-SNAPSHOT-all.jar"
JAR_PATH="$REPO_ROOT/target/$JAR_NAME"

cd "$DIR"

BUILD_CONFIGURATION="${JCODEFORGE_BUILD_CONFIGURATION:-release}"
if [[ "$BUILD_CONFIGURATION" != "release" && "$BUILD_CONFIGURATION" != "debug" ]]; then
  echo "Unsupported JCODEFORGE_BUILD_CONFIGURATION: $BUILD_CONFIGURATION" >&2
  exit 2
fi
echo "[build-app] Building Swift ${BUILD_CONFIGURATION}…"
# The repository may be backed by a macOS File Provider. SwiftPM writes its
# build database and YAML plan in place, and provider conflict copies can make
# those files transiently unreadable or appear modified during linking. Keep
# generated compiler state in a local scratch directory outside the workspace.
SWIFT_SCRATCH_PATH="${JCODEFORGE_SWIFT_SCRATCH_PATH:-${TMPDIR:-/tmp}/JCodeForgeDesktopSwiftBuild}"
mkdir -p "$SWIFT_SCRATCH_PATH"
# --disable-sandbox: SwiftPM's manifest sandbox fails under restricted
# environments (sandbox-exec Operation not permitted); the build itself is
# unchanged and this keeps the packaging script portable.
swift build -c "$BUILD_CONFIGURATION" --scratch-path "$SWIFT_SCRATCH_PATH" --disable-sandbox

BIN="$SWIFT_SCRATCH_PATH/$BUILD_CONFIGURATION/JCodeForgeDesktop"
if [[ ! -f "$BIN" ]]; then
  echo "Built binary not found at $BIN" >&2
  exit 1
fi

OUTPUT_ROOT="${JCODEFORGE_APP_OUTPUT_DIR:-${TMPDIR:-/tmp}/JCodeForgeDesktopBuild}"
APP="$OUTPUT_ROOT/JCodeForgeDesktop.app"
echo "[build-app] Assembling $APP"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS"
mkdir -p "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/JCodeForgeDesktop"

if [[ -f "$JAR_PATH" ]]; then
  cp "$JAR_PATH" "$APP/Contents/Resources/jcodeforge-bridge.jar"
  echo "[build-app] Bundled JAR"
else
  echo "[build-app] WARNING: JAR not found at $JAR_PATH - set the path in Settings → Runtime after first launch." >&2
fi

# App icon (generate if missing, then bundle it).
if [[ ! -f "$DIR/build/AppIcon.icns" ]]; then
  "$DIR/make-icon.sh" >/dev/null
fi
if [[ -f "$DIR/build/AppIcon.icns" ]]; then
  cp "$DIR/build/AppIcon.icns" "$APP/Contents/Resources/AppIcon.icns"
  echo "[build-app] Bundled icon"
fi

cat > "$APP/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>JCodeForge Desktop</string>
  <key>CFBundleDisplayName</key><string>JCodeForge Desktop</string>
  <key>CFBundleIdentifier</key><string>dev.jcodeforge.desktop</string>
  <key>CFBundleVersion</key><string>$(date +%Y%m%d%H%M%S)</string>
  <key>CFBundleShortVersionString</key><string>0.1.0</string>
  <key>CFBundleExecutable</key><string>JCodeForgeDesktop</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>LSUIElement</key><false/>
  <key>NSDocumentsFolderUsageDescription</key>
  <string>JCodeForge needs access to projects you explicitly open in Documents.</string>
  <key>NSDesktopFolderUsageDescription</key>
  <string>JCodeForge needs access to projects you explicitly open on the Desktop.</string>
</dict>
</plist>
PLIST

# Finder/provenance metadata inherited by a generated bundle invalidates its
# resource seal on newer macOS releases. The default output is outside synced
# workspaces for that reason; still clear metadata before signing.
xattr -cr "$APP" 2>/dev/null || true
xattr -d com.apple.FinderInfo "$APP" 2>/dev/null || true
xattr -d 'com.apple.fileprovider.fpfs#P' "$APP" 2>/dev/null || true

# Prefer a stable Apple Development identity when one is installed. Besides
# matching normal macOS development practice, a stable designated requirement
# lets Keychain trust survive rebuilds. CI/non-Apple hosts retain the ad-hoc
# fallback and can inject an identity explicitly with JCODEFORGE_CODE_SIGN_IDENTITY.
SIGN_IDENTITY="${JCODEFORGE_CODE_SIGN_IDENTITY:-}"
if [[ -z "$SIGN_IDENTITY" ]] && command -v security >/dev/null; then
  SIGN_IDENTITY="$(security find-identity -v -p codesigning 2>/dev/null | awk -F '"' '/Apple Development:/{print $2; exit}')"
fi

if [[ -n "$SIGN_IDENTITY" ]]; then
  echo "[build-app] Signing with $SIGN_IDENTITY"
  codesign -s "$SIGN_IDENTITY" --force --deep --options runtime "$APP" >/dev/null
else
  echo "[build-app] Ad-hoc signing (set JCODEFORGE_CODE_SIGN_IDENTITY for stable Keychain access)"
  codesign -s - --force --deep "$APP" >/dev/null 2>&1 \
    || echo "[build-app] codesign skipped (codesign unavailable)"
fi

echo "[build-app] Done:"
echo "  $APP"
echo
echo "Launch by double-clicking, or copy to /Applications or ~/Applications:"
echo "  cp -R \"$APP\" /Applications/   (may need sudo for /Applications; use ~/Applications to avoid it)"
