import SwiftUI

@main
struct EKGApp: App {
    @StateObject private var model = AppModel()

    init() {
        #if DEBUG
        DebugAppearance.listen()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            RootView().environmentObject(model)
        }
    }
}

struct RootView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        if !model.noticeAccepted {
            NoticeView()
        } else {
            TabView(selection: $model.tab) {
                RecordView()
                    .tabItem { Label("Aufnahme", systemImage: "waveform.path.ecg") }
                    .tag(Tab.record)
                ListView()
                    .tabItem { Label("Aufzeichnungen", systemImage: "list.bullet") }
                    .tag(Tab.list)
            }
        }
    }
}

/** Erster Start: derselbe Hinweis wie am Karoo. */
struct NoticeView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Kein Medizinprodukt").font(.title.bold()).padding(.top, 24)
                Card {
                    Text("Diese App zeichnet das EKG deines Brustgurts auf. Sie stellt keine Diagnose und ersetzt keine ärztliche Untersuchung.")
                    Text("Bei Beschwerden (Brustschmerz, Atemnot, Schwindel, Herzstolpern) Fahrt abbrechen und zum Arzt, im Notfall 112.").bold()
                    Text("Die Daten bleiben auf diesem iPhone, bis du sie selbst exportierst oder löschst.")
                }
                PrimaryButton("Verstanden") { model.acceptNotice() }
            }
            .padding()
        }
        .background(Palette.background)
    }
}
