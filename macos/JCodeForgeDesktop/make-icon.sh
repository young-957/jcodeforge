#!/usr/bin/env bash
# Generates AppIcon.icns for the .app bundle: a blue→indigo rounded square with
# a white hammer symbol (the "forge" mark). Uses CoreGraphics via a Swift script,
# then iconutil to package the .iconset into .icns.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$DIR/build"
ICONSET="$BUILD_DIR/AppIcon.iconset"
ICNS="$BUILD_DIR/AppIcon.icns"
rm -rf "$ICONSET" "$ICNS"
mkdir -p "$ICONSET"

swift - "$ICONSET" <<'SWIFT'
import AppKit

let outDir = CommandLine.arguments[1]

func drawIcon(size: CGFloat) -> NSImage {
    let image = NSImage(size: NSSize(width: size, height: size))
    image.lockFocus()
    let ctx = NSGraphicsContext.current!.cgContext
    let rect = CGRect(x: 0, y: 0, width: size, height: size)
    // Rounded-square clip + vertical gradient background.
    let radius = size * 0.22
    ctx.addPath(CGPath(roundedRect: rect, cornerWidth: radius, cornerHeight: radius, transform: nil))
    ctx.clip()
    let colors = [NSColor(srgbRed: 0.18, green: 0.19, blue: 0.24, alpha: 1).cgColor,
                  NSColor(srgbRed: 0.08, green: 0.09, blue: 0.12, alpha: 1).cgColor] as CFArray
    let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0, 1])!
    ctx.drawLinearGradient(grad, start: CGPoint(x: 0, y: size), end: CGPoint(x: size, y: 0), options: [])
    // Ember-orange forge flame, centered.
    if let flame = tintedSymbol("flame.fill", pointSize: size * 0.56,
                                color: NSColor(srgbRed: 1.0, green: 0.54, blue: 0.22, alpha: 1)) {
        let hs = flame.size
        let r = NSRect(x: (size - hs.width) / 2, y: (size - hs.height) / 2, width: hs.width, height: hs.height)
        flame.draw(in: r)
    }
    image.unlockFocus()
    return image
}

/// Renders an SF Symbol filled with a solid color by masking a color swatch with
/// the symbol's alpha (template tinting does not apply via NSImage.draw on macOS).
func tintedSymbol(_ name: String, pointSize: CGFloat, color: NSColor) -> NSImage? {
    let config = NSImage.SymbolConfiguration(pointSize: pointSize, weight: .bold)
    guard let symbol = NSImage(systemSymbolName: name, accessibilityDescription: nil)?
        .withSymbolConfiguration(config) else { return nil }
    let tinted = NSImage(size: symbol.size)
    tinted.lockFocus()
    color.drawSwatch(in: NSRect(origin: .zero, size: symbol.size))
    symbol.draw(in: NSRect(origin: .zero, size: symbol.size), from: .zero,
                operation: .destinationIn, fraction: 1.0)
    tinted.unlockFocus()
    return tinted
}

func savePNG(_ image: NSImage, size: CGFloat, name: String) {
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(size), pixelsHigh: Int(size),
                               bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                               colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
    image.draw(in: NSRect(x: 0, y: 0, width: size, height: size))
    NSGraphicsContext.restoreGraphicsState()
    let url = URL(fileURLWithPath: outDir).appendingPathComponent(name)
    try! rep.representation(using: .png, properties: [:])!.write(to: url)
}

let sizes: [(CGFloat, String)] = [
    (16, "icon_16x16.png"), (32, "icon_16x16@2x.png"),
    (32, "icon_32x32.png"), (64, "icon_32x32@2x.png"),
    (128, "icon_128x128.png"), (256, "icon_128x128@2x.png"),
    (256, "icon_256x256.png"), (512, "icon_256x256@2x.png"),
    (512, "icon_512x512.png"), (1024, "icon_512x512@2x.png"),
]
for (size, name) in sizes {
    savePNG(drawIcon(size: size), size: size, name: name)
}
print("rendered \(sizes.count) pngs")
SWIFT

iconutil -c icns "$ICONSET" -o "$ICNS"
echo "Icon: $ICNS"
