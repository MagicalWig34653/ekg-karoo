import EkgCore
import UIKit

/**
 * Nur im Debug-Bau: Startargumente, mit denen die UI-Tests Zustände herstellen, die es im Simulator nicht gibt
 * (Funkaussetzer, Bluetooth-Zustände, gescheiterter Export). Im Release-Bau immer leer.
 */
struct DebugOptions {
    var reset = false
    var outages: [KotlinLongRange] = []
    var bluetooth: String?
    var exportFails = false
    var exportSeconds = 0.0

    init() {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        func value(_ flag: String) -> String? {
            args.firstIndex(of: flag).flatMap { args.indices.contains($0 + 1) ? args[$0 + 1] : nil }
        }
        reset = args.contains("-reset")
        exportFails = args.contains("-exportFails")
        exportSeconds = value("-exportSeconds").flatMap(Double.init) ?? 0
        bluetooth = value("-bt")
        // „-outage 6-18“: in diesen Sekunden nach dem Start ist der Gurt weg
        if let parts = value("-outage")?.split(separator: "-").compactMap({ Int64($0) }), parts.count == 2 {
            outages = [KotlinLongRange(start: parts[0] * 1000, endInclusive: parts[1] * 1000)]
        }
        #endif
    }
}

#if DEBUG
/**
 * Hell/dunkel für die UI-Test-Bilder: `XCUIDevice.appearance` wirkt im iOS-27-Simulator nicht, deshalb schaltet
 * die App auf ein Signal des Tests selbst um.
 */
enum DebugAppearance {
    static func listen() {
        for name in ["de.linolaske.ekg.hell", "de.linolaske.ekg.dunkel"] {
            CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), nil, { _, _, name, _, _ in
                let dark = (name?.rawValue as String?)?.hasSuffix("dunkel") == true
                DispatchQueue.main.async {
                    for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
                        for window in scene.windows { window.overrideUserInterfaceStyle = dark ? .dark : .light }
                    }
                }
            }, name as CFString, nil, .deliverImmediately)
        }
    }
}
#endif
