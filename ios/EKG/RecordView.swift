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
            SecondaryButton("Gurt wählen", height: 44) { choosing = true }
        }
        Card {
            HStack {
                Text("Signal").font(.subheadline).foregroundStyle(Palette.muted)
                Spacer()
                contactLabel(model.contact)
            }
            trace
            if model.contact == .poor {
                Text("Gurt anfeuchten, fester anlegen, direkt auf die Haut.").font(.subheadline).foregroundStyle(Palette.warn)
            }
        }
        PrimaryButton("Aufzeichnung starten", height: 64) { model.start() }
    }

    private var trace: some View {
        TraceView(values: model.live, slots: 6 * 130)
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
            Card { trace }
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
        if f.kind == .stopped {
            PrimaryButton("Weiter aufzeichnen", height: 64) { model.resume() }
            SecondaryButton("Fertig") { model.finish() }
        } else {
            PrimaryButton("Marker setzen", height: 72) { model.marker() }
            SecondaryButton(f.kind == .stopArmed ? "STOPP bestätigen" : "STOPP",
                            color: Palette.danger, height: 56) { model.stopTap() }
        }
    }
}
