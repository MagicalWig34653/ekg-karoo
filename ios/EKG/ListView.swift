import EkgCore
import SwiftUI

struct ListView: View {
    @EnvironmentObject private var model: AppModel
    @State private var path: [String] = []

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(spacing: 10) {
                    if model.recordings.isEmpty {
                        Card {
                            Text("Noch keine Aufzeichnung.").font(.title3.bold())
                            Text("Starte sie unter „Aufnahme“.")
                            if model.choice.isExample {
                                Text("Noch ist kein Gurt gewählt: Bis dahin werden Beispieldaten aufgezeichnet.")
                                    .foregroundStyle(Palette.warn)
                            }
                        }
                        PrimaryButton("Zur Aufnahme") { model.tab = .record }
                    } else {
                        Text(summary).font(.footnote).foregroundStyle(Palette.muted)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        ForEach(model.recordings, id: \.id) { item in
                            NavigationLink(value: item.id) { row(item) }.buttonStyle(.plain)
                                .accessibilityIdentifier("recording")
                        }
                    }
                    NotMedical()
                }
                .padding()
            }
            .background(Palette.background)
            .navigationTitle("Aufzeichnungen")
            .navigationDestination(for: String.self) { id in DetailView(id: id) }
            .onAppear { model.refreshList() }
        }
    }

    private var summary: String {
        let n = model.recordings.count
        let bytes = model.recordings.reduce(Int64(0)) { $0 + $1.sizeBytes }
        return "\(n) \(n == 1 ? "Aufzeichnung" : "Aufzeichnungen") · \(Format.shared.bytes(n: bytes)) belegt"
    }

    private func row(_ item: RecordingSummary) -> some View {
        let status = Status(item, active: item.id == model.activeId)
        return Card {
            HStack {
                Text(item.date.short).font(.headline)
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
            }
            Text("\(status.duration(item)) · \(item.markerCount) Marker · \(item.strap ?? "Gurt unbekannt")")
                .font(.subheadline).foregroundStyle(Palette.muted)
            Text(status.text).font(.subheadline).foregroundStyle(status.color)
        }
        .foregroundStyle(Palette.text)
        .accessibilityElement(children: .combine)
    }
}

/** Zustand einer Aufzeichnung in Liste und Detail; dieselben Worte wie am Karoo. */
struct Status {
    let text: String
    let color: Color

    init(_ s: RecordingSummary, active: Bool) {
        let export = s.exported ? "exportiert" : "noch nicht exportiert"
        if active { (text, color) = ("● läuft gerade", Palette.danger) }
        else if s.state == .unreadable { (text, color) = ("⚠ Datei nicht lesbar", Palette.danger) }
        else if s.state == .damaged { (text, color) = ("⚠ beschädigt · \(export)", Palette.warn) }
        else if s.state == .recovered { (text, color) = ("↻ wiederhergestellt, Ende fehlt · \(export)", Palette.warn) }
        else if s.gapSeconds > 0 { (text, color) = ("⚠ Lücken \(Format.shared.short(sec: s.gapSeconds)) · \(export)", Palette.warn) }
        else { (text, color) = ("✓ komplett · \(export)", Palette.good) }
    }

    func duration(_ s: RecordingSummary) -> String {
        s.state == .unreadable ? "?" : Format.shared.duration(sec: s.durationSec)
    }
}
