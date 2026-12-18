import SwiftUI

/** Kennwert für „hier fehlt das Signal“ (wie `JournalContents.MISSING`). */
let missingValue = Int16.min

/**
 * EKG-Kurve auf Raster: 0,2 s senkrecht, 0,5 mV waagrecht. [slots] ist die Breite in Werten; kürzere Daten
 * stehen rechts (Live). Fehlende Werte bleiben leer und grau hinterlegt, Marker sind blaue Striche.
 */
struct TraceView: View {
    let values: [Int16]
    let slots: Int
    var markers: [Int] = [] // Positionen in Werten ab dem ersten Wert von values
    var height: CGFloat = 160

    var body: some View {
        Canvas { ctx, size in
            let real = values.filter { $0 != missingValue }
            let lo = Double(real.min() ?? 0), hi = Double(real.max() ?? 0)
            let range = max(hi - lo, 2000) // mindestens 2 mV, damit Rauschen nicht wie ein Signal aussieht
            let mid = (hi + lo) / 2
            let offset = slots - values.count
            func x(_ i: Int) -> CGFloat { CGFloat(i + offset) / CGFloat(max(slots - 1, 1)) * size.width }
            func y(_ v: Double) -> CGFloat { size.height / 2 - CGFloat((v - mid) / (range * 1.15)) * size.height }

            var grid = Path()
            for i in stride(from: 0, through: slots, by: 26) { // 0,2 s bei 130 Hz
                let gx = CGFloat(i) / CGFloat(slots) * size.width
                grid.move(to: CGPoint(x: gx, y: 0)); grid.addLine(to: CGPoint(x: gx, y: size.height))
            }
            for level in stride(from: ((mid - range) / 500).rounded(.up) * 500, through: mid + range, by: 500) {
                grid.move(to: CGPoint(x: 0, y: y(level))); grid.addLine(to: CGPoint(x: size.width, y: y(level)))
            }
            ctx.stroke(grid, with: .color(Palette.line.opacity(0.45)), lineWidth: 0.5)

            var path = Path()
            var down = false
            var gapStart: Int?
            func closeGap(_ end: Int) {
                guard let start = gapStart else { return }
                let rect = CGRect(x: x(start), y: 0, width: max(x(end) - x(start), 1), height: size.height)
                ctx.fill(Path(rect), with: .color(Palette.warn.opacity(0.18)))
                if rect.width > 56 { ctx.draw(Text("Lücke").font(.caption).foregroundColor(Palette.warn), at: CGPoint(x: rect.midX, y: 12)) }
                gapStart = nil
            }
            for (i, v) in values.enumerated() {
                if v == missingValue {
                    down = false
                    if gapStart == nil { gapStart = i }
                    continue
                }
                closeGap(i)
                let p = CGPoint(x: x(i), y: y(Double(v)))
                if down { path.addLine(to: p) } else { path.move(to: p) }
                down = true
            }
            closeGap(values.count)
            ctx.stroke(path, with: .color(Palette.text), style: StrokeStyle(lineWidth: 1.4, lineJoin: .round))

            for m in markers {
                var line = Path()
                line.move(to: CGPoint(x: x(m), y: 0)); line.addLine(to: CGPoint(x: x(m), y: size.height))
                ctx.stroke(line, with: .color(Palette.primary), lineWidth: 2)
                ctx.draw(Text("Marker").font(.caption2.bold()).foregroundColor(Palette.primary),
                         at: CGPoint(x: min(max(x(m), 24), size.width - 24), y: size.height - 8))
            }
        }
        .frame(height: height)
    }
}
