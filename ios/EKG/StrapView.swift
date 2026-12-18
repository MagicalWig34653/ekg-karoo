import EkgCore
import SwiftUI

/** Gurt wählen: Polar H10 suchen oder mit Beispieldaten arbeiten. */
struct StrapView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        StrapList(scanner: StrapScanner(fake: model.debug.bluetooth), choice: model.choice) { next in
            model.choose(next)
            dismiss()
        } close: {
            dismiss()
        }
    }
}

private struct StrapList: View {
    @StateObject var scanner: StrapScanner
    let choice: StrapChoice
    let choose: (StrapChoice) -> Void
    let close: () -> Void

    init(scanner: @autoclosure @escaping () -> StrapScanner, choice: StrapChoice,
         choose: @escaping (StrapChoice) -> Void, close: @escaping () -> Void) {
        _scanner = StateObject(wrappedValue: scanner())
        self.choice = choice
        self.choose = choose
        self.close = close
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Polar H10").font(.headline)
                    h10
                    Text("Ohne Gurt").font(.headline)
                    Card(accent: choice == .example ? Palette.primary : nil) {
                        Text("Beispieldaten").bold()
                        Text("Nachgespieltes Signal zum Ausprobieren. Kein EKG von dir.")
                            .font(.subheadline).foregroundStyle(Palette.muted)
                        SecondaryButton(choice == .example ? "✓ Gewählt" : "Beispieldaten wählen", height: 44) { choose(.example) }
                    }
                    Card(accent: choice == .mitbih ? Palette.primary : nil) {
                        Text("Forschungs-EKG").bold()
                        Text(MitBihSource.companion.ATTRIBUTION).font(.subheadline).foregroundStyle(Palette.muted)
                        SecondaryButton(choice == .mitbih ? "✓ Gewählt" : "Forschungs-EKG wählen", height: 44) { choose(.mitbih) }
                    }
                }
                .padding()
            }
            .background(Palette.background)
            .navigationTitle("Gurt wählen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Schließen", action: close) } }
            .onAppear { scanner.start() }
            .onDisappear { scanner.stop() }
        }
    }

    @ViewBuilder private var h10: some View {
        switch scanner.state {
        case .off:
            message("Bluetooth ist aus.", "Schalte Bluetooth im Kontrollzentrum oder in den Einstellungen ein.", retry: true)
        case .denied:
            message("Die App darf Bluetooth nicht nutzen.", "Erlaube Bluetooth für „EKG“ in den Einstellungen.", retry: false)
            PrimaryButton("Einstellungen öffnen") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
        case .unsupported:
            message("Dieses Gerät hat kein Bluetooth.", "Mit Beispieldaten lässt sich alles ausprobieren.", retry: false)
        case .searching:
            Card {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Suche läuft …")
                }
                Text("Gurt anlegen und Elektroden anfeuchten, sonst schaltet er sich nicht ein.")
                    .font(.subheadline).foregroundStyle(Palette.muted)
            }
        case .nothingFound:
            message("Kein Gurt gefunden.", "Gurt anlegen, Elektroden anfeuchten und nah ans iPhone halten.", retry: true)
        case .found:
            ForEach(scanner.straps) { strap in
                let chosen = isChosen(strap.id)
                Card(accent: chosen ? Palette.primary : nil) {
                    Text(strap.name).bold()
                    SecondaryButton(chosen ? "✓ Gewählt" : "Verbinden", height: 44) { choose(.h10(strap.id, strap.name)) }
                }
            }
        }
    }

    private func isChosen(_ id: UUID) -> Bool {
        if case let .h10(current, _) = choice { return current == id }
        return false
    }

    private func message(_ title: String, _ text: String, retry: Bool) -> some View {
        Card(accent: Palette.warn) {
            Text(title).bold().foregroundStyle(Palette.warn)
            Text(text).font(.subheadline)
            if retry { SecondaryButton("Noch einmal suchen", height: 44) { scanner.start() } }
        }
    }
}
