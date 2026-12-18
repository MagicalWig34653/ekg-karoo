import EkgCore
import SwiftUI

/** Eine Aufzeichnung: EKG in 6-s-Ausschnitten, Marker zum Anspringen, Export und Löschen. */
struct DetailView: View {
    let id: String
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var contents: JournalContents?
    @State private var start = 0.0 // Beginn des Ausschnitts in s
    @State private var exporting = false
    @State private var files: [URL] = []
    @State private var exportError = false
    @State private var confirmDelete = false

    private let window = 6.0
    private var item: RecordingSummary? { model.recordings.first { $0.id == id } }
    private var active: Bool { id == model.activeId }

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                if let item {
                    viewer(item)
                    facts(item)
                    actions(item)
                }
                NotMedical()
            }
            .padding()
        }
        .background(Palette.background)
        .navigationTitle(item?.date.short ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .onAppear { contents = model.contents(id) }
        // Hinweisfenster statt Aktionsblatt: dort bleibt „Abbrechen“ sichtbar
        .alert("Aufzeichnung löschen?", isPresented: $confirmDelete) {
            Button("Endgültig löschen", role: .destructive) {
                model.delete(id)
                dismiss()
            }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            if let item {
                Text("\(item.date.short) · \(Format.shared.duration(sec: item.durationSec)) wird vom iPhone gelöscht. "
                     + (item.exported ? "Schon exportiert. Die Dateien in der Dateien-App bleiben."
                                      : "Noch nicht exportiert: danach ist sie unwiederbringlich weg."))
            }
        }
    }

    @ViewBuilder private func viewer(_ item: RecordingSummary) -> some View {
        if let c = contents, c.sampleCount > 0 {
            let rate = Double(c.sampleRateHz)
            let total = Double(c.sampleCount) / rate
            let from = Int(start * rate)
            let count = Int(window * rate)
            let k = c.window(from: Int32(from), count: Int32(min(count, Int(c.sampleCount) - from)))
            let values = (0..<k.size).map { k.get(index: $0) }
            let markers = c.markers.map { Int($0.sampleIndex) - from }.filter { $0 >= 0 && $0 <= count }
            Card {
                Text("EKG \(Format.shared.short(sec: start)) – \(Format.shared.short(sec: min(start + window, total))) von \(Format.shared.short(sec: total))")
                    .font(.subheadline).foregroundStyle(Palette.muted)
                    .accessibilityIdentifier("windowLabel")
                TraceView(values: values, slots: count, markers: markers, height: 200)
                    .accessibilityElement()
                    .accessibilityLabel("Aufgezeichnetes EKG")
                    .accessibilityValue("\(values.filter { $0 != missingValue }.count) Werte")
                    .accessibilityIdentifier("recordedTrace")
                    .gesture(DragGesture(minimumDistance: 20).onEnded { g in
                        move(g.translation.width < 0 ? window : -window, total: total)
                    })
                HStack(spacing: 10) {
                    SecondaryButton("‹ Zurück", height: 44) { move(-window, total: total) }
                    SecondaryButton("Weiter ›", height: 44) { move(window, total: total) }
                }
                if total > window {
                    Slider(value: $start, in: 0...(total - window)).accessibilityLabel("Stelle in der Aufzeichnung")
                }
                Text("Raster: 0,2 s und 0,5 mV, ungefiltert").font(.caption).foregroundStyle(Palette.muted)
            }
            if !c.markers.isEmpty {
                Card {
                    ForEach(Array(c.markers.enumerated()), id: \.offset) { n, m in
                        let at = Double(m.sampleIndex) / rate
                        Button {
                            start = max(0, min(at - window / 2, total - window))
                        } label: {
                            HStack {
                                Text("Marker \(n + 1)").bold()
                                Spacer()
                                Text("bei \(Format.shared.short(sec: at)) ›").foregroundStyle(Palette.muted)
                            }
                            .frame(minHeight: 44)
                        }
                        .foregroundStyle(Palette.primary)
                        .accessibilityIdentifier("marker\(n + 1)")
                    }
                }
            }
        } else {
            Card(accent: Palette.danger) {
                Text("⚠ Diese Aufzeichnung lässt sich nicht anzeigen.").font(.headline).foregroundStyle(Palette.danger)
                Text("Die Datei ist leer oder nicht lesbar. Du kannst sie löschen.")
            }
        }
    }

    private func move(_ by: Double, total: Double) {
        start = max(0, min(start + by, max(0, total - window)))
    }

    private func facts(_ item: RecordingSummary) -> some View {
        let status = Status(item, active: active)
        return Card {
            Text(status.text).font(.headline).foregroundStyle(status.color)
            Pair(label: "Dauer", value: status.duration(item))
            Pair(label: "Lücken", value: item.gapSeconds > 0 ? Format.shared.short(sec: item.gapSeconds) : "keine")
            Pair(label: "Marker", value: "\(item.markerCount)")
            Pair(label: "Gurt", value: item.strap ?? "unbekannt")
            Pair(label: "Größe", value: Format.shared.bytes(n: item.sizeBytes))
        }
    }

    @ViewBuilder private func actions(_ item: RecordingSummary) -> some View {
        if active {
            Card { Text("Export und Löschen gehen, sobald die Aufzeichnung beendet ist.") }
            PrimaryButton("Zur Aufnahme") { model.tab = .record }
        } else {
            if exporting {
                Card {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Export läuft … Bitte die App offen lassen.")
                    }
                }
            } else if !files.isEmpty {
                Card(accent: Palette.good) {
                    Text("✓ Exportiert").font(.headline).foregroundStyle(Palette.good)
                    Text("\(files.count) Dateien mit Prüfsumme, auch in der Dateien-App unter „Auf meinem iPhone › EKG“.")
                        .font(.subheadline).foregroundStyle(Palette.muted)
                    ForEach(files, id: \.self) { url in
                        // Umbruch nur vor der Endung, nicht mitten in „ereignisse“
                        Text(url.lastPathComponent.replacingFirst(".", with: "\u{200B}.")).font(.subheadline.bold())
                        Text(size(url)).font(.caption).foregroundStyle(Palette.muted)
                    }
                    ShareLink(items: files) { Label("Teilen", systemImage: "square.and.arrow.up") }
                        .buttonStyle(FilledButtonStyle(background: Palette.primary, foreground: Palette.onPrimary))
                }
            } else if exportError {
                Card(accent: Palette.danger) {
                    Text("⚠ Export gescheitert").font(.headline).foregroundStyle(Palette.danger)
                    Text("Es wurde nichts Halbes abgelegt. Die Aufzeichnung ist unverändert auf dem iPhone. Ist der Speicher voll?")
                }
                PrimaryButton("Noch einmal versuchen") { export(item) }
            } else if item.state != .unreadable {
                PrimaryButton("Exportieren (EDF+ und CSV)") { export(item) }
            }
            SecondaryButton("Löschen", color: Palette.danger) { confirmDelete = true }
                .disabled(exporting)
                .opacity(exporting ? 0.4 : 1)
        }
    }

    private func size(_ url: URL) -> String {
        Format.shared.bytes(n: Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0))
    }

    private func export(_ item: RecordingSummary) {
        exporting = true
        exportError = false
        Task {
            switch await model.export(item) {
            case .success(let urls): files = urls
            case .failure: exportError = true
            }
            exporting = false
        }
    }
}

extension String {
    func replacingFirst(_ target: String, with: String) -> String {
        guard let r = range(of: target) else { return self }
        return replacingCharacters(in: r, with: with)
    }
}
