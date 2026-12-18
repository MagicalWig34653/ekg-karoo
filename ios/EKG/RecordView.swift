import EkgCore
import SwiftUI

/** Aufnahme: Gurt und Kurve vor dem Start, während der Aufzeichnung Zeit, Zustand, Marker und STOPP. */
struct RecordView: View {
    @EnvironmentObject private var model: AppModel
    @State private var choosing = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if let f = model.field {
                        if f.kind == .off { idle(f) } else { running(f) }
                    }
                    NotMedical()
                }
                .padding()
            }
            .background(Palette.background)
            // Die Hauptknöpfe stehen fest über der Tab-Leiste, nie dahinter und nie erst nach Scrollen
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let f = model.field {
                    VStack(spacing: 10) { buttons(f) }
                        .padding(.horizontal)
                        .padding(.vertical, 10)
                        .background(Palette.background)
                }
            }
            .navigationTitle(title)
            .sheet(isPresented: $choosing) { StrapView() }
            .alert("Fehler", isPresented: Binding(get: { model.error != nil }, set: { if !$0 { model.error = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(model.error ?? "") }
        }
    }

    private var title: String {
        guard let f = model.field, f.kind != .off else { return "Aufnahme" }
        return f.title
    }

    @ViewBuilder private func idle(_ f: Field) -> some View {
        Card(accent: model.choice.isExample ? Palette.warn : nil) {
            Text("Gurt").font(.subheadline).foregroundStyle(Palette.muted)
            Text(f.headline).font(.title3.bold()).accessibilityIdentifier("strapState")
            if model.choice.isExample {
                Text("Nachgespieltes Signal zum Ausprobieren ohne Gurt. Kein EKG von dir.")
                    .font(.subheadline).foregroundStyle(Palette.warn)
            }
            Pair(label: "Gurt-Akku", value: model.battery.map { "\($0) %" } ?? "unbekannt")
            if !model.choice.isExample && !model.linked {
                Text("Gurt anlegen und die Elektroden anfeuchten: Er schaltet sich erst auf der Haut ein.")
                    .font(.subheadline).foregroundStyle(Palette.warn)
            }
            SecondaryButton("Gurt wählen", height: 44) { choosing = true }
        }
        Card {
            HStack {
                Text("Signal").font(.subheadline).foregroundStyle(Palette.muted)
                Spacer()
                contactLabel(model.contact)
            }
            trace(height: 160)
            if model.contact == .poor {
                Text("Gurt anfeuchten, fester anlegen, direkt auf die Haut.").font(.subheadline).foregroundStyle(Palette.warn)
            }
        }
    }

    @ViewBuilder private func buttons(_ f: Field) -> some View {
        switch f.kind {
        case .off:
            PrimaryButton("Aufzeichnung starten", height: 60) { model.start() }
        case .stopped:
            PrimaryButton("Weiter aufzeichnen", height: 60) { model.resume() }
            SecondaryButton("Fertig") { model.finish() }
        default:
            PrimaryButton("Marker setzen", height: 64) { model.marker() }
            SecondaryButton(f.kind == .stopArmed ? "STOPP bestätigen" : "STOPP", color: Palette.danger) { model.stopTap() }
        }
    }

    private func trace(height: CGFloat) -> some View {
        TraceView(values: model.live, slots: 6 * 130, height: height)
            .accessibilityElement()
            .accessibilityLabel("EKG-Kurve, letzte 6 Sekunden")
            .accessibilityValue("\(model.live.count) Werte")
            .accessibilityIdentifier("liveTrace")
    }

    @ViewBuilder private func contactLabel(_ c: ContactState?) -> some View {
        switch c {
        case .good: Text("● Kontakt gut").foregroundStyle(Palette.good).font(.subheadline.bold())
        case .poor: Text("▲ Kontakt schlecht").foregroundStyle(Palette.warn).font(.subheadline.bold())
        case .checking: Text("Kontakt wird geprüft …").foregroundStyle(Palette.muted).font(.subheadline)
        default: Text("✕ Kein Signal").foregroundStyle(Palette.danger).font(.subheadline.bold())
        }
    }

    private func color(_ kind: FieldKind) -> Color {
        switch kind {
        case .running: return Palette.good
        case .poor, .manualPause, .stopArmed: return Palette.warn
        case .strapLost: return Palette.danger
        default: return Palette.text
        }
    }

    @ViewBuilder private func running(_ f: Field) -> some View {
        Card(accent: f.kind == .strapLost ? Palette.danger : f.kind == .stopArmed ? Palette.warn : nil) {
            Text(f.headline).font(.title2.bold()).foregroundStyle(color(f.kind)).accessibilityIdentifier("headline")
            if let d = f.detail { Text(d).font(.subheadline).foregroundStyle(Palette.muted) }
        }
        if f.kind != .stopped {
            Card { trace(height: 120) } // flach, damit die Werte darunter über den Knöpfen bleiben
        }
        if let w = f.storageWarning {
            Card(accent: Palette.warn) {
                Text(w).foregroundStyle(Palette.warn)
                if !w.hasPrefix("Speichern") { SecondaryButton("Verstanden", height: 44) { model.dismissStorage() } }
            }
        }
        Card {
            Pair(label: "Gurt", value: model.choice.name, color: model.choice.isExample ? Palette.warn : Palette.text)
            Pair(label: "Gurt-Akku", value: f.batteryText)
            Pair(label: "Gespeichert", value: f.savedText ?? "")
            Pair(label: "Lücken", value: f.gapText)
            Pair(label: "Marker", value: f.markerText)
        }
    }
}
