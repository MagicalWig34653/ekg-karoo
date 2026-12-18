// Erzeugt das App-Symbol (eigene Zeichnung, eine EKG-Zacke): swift icon.swift
import AppKit

let size = 1024
let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                    space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
ctx.setFillColor(CGColor(srgbRed: 0.067, green: 0.38, blue: 0.77, alpha: 1))
ctx.fill(CGRect(x: 0, y: 0, width: size, height: size))
let points: [(CGFloat, CGFloat)] = [(96, 512), (300, 512), (356, 592), (412, 512), (460, 512), (520, 260), (596, 820),
                                    (656, 512), (724, 512), (784, 640), (844, 512), (928, 512)]
ctx.setStrokeColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1))
ctx.setLineWidth(52); ctx.setLineJoin(.round); ctx.setLineCap(.round)
ctx.move(to: CGPoint(x: points[0].0, y: points[0].1))
for p in points.dropFirst() { ctx.addLine(to: CGPoint(x: p.0, y: p.1)) }
ctx.strokePath()
let png = NSBitmapImageRep(cgImage: ctx.makeImage()!).representation(using: .png, properties: [:])!
try! png.write(to: URL(fileURLWithPath: "EKG/Assets.xcassets/AppIcon.appiconset/icon.png"))
