import XCTest

/**
 * E2E der iPhone-App mit nachgespielten H10-Paketen (der Simulator hat kein Bluetooth). Echte App, echter Kern,
 * echte Dateien; die Zustände, die es im Simulator nicht gibt, kommen über Startargumente (nur Debug-Bau).
 * Jedes Bild entsteht hell und dunkel in SHOTS_DIR.
 */
final class E2ETests: XCTestCase {
    private var app = XCUIApplication()

    override func setUp() {
        continueAfterFailure = false
    }

    // MARK: Haupterfolg

    func testFirstStartRecordListExportDelete() {
        launch("-reset")
        see("Kein Medizinprodukt")
        shot("01-hinweis")
        app.buttons["Verstanden"].tap()

        label("strapState", contains: "Beispieldaten bereit")
        see("● Kontakt gut", timeout: 30)
        shot("02-aufnahme-bereit")

        app.buttons["Aufzeichnung starten"].tap()
        label("headline", contains: "Kontakt gut", timeout: 30)
        app.buttons["Marker setzen"].tap()
        see("1 Marker", contains: true)
        shot("03-aufnahme-laeuft")

        app.buttons["STOPP"].tap()
        XCTAssertTrue(app.buttons["STOPP bestätigen"].waitForExistence(timeout: 3), "ein Tippen stoppt nicht")
        // die Frage verfällt nach 5 s: für jedes Bild notfalls neu stellen
        shot("04-stopp-bestaetigen") { if self.app.buttons["STOPP"].exists { self.app.buttons["STOPP"].tap() } }
        XCTAssertTrue(app.buttons["STOPP"].waitForExistence(timeout: 8), "ohne zweites Tippen läuft sie weiter")
        XCTAssertTrue(app.buttons["STOPP"].isHittable && app.buttons["Marker setzen"].isHittable, "Knöpfe nicht verdeckt")
        app.buttons["STOPP"].tap()
        app.buttons["STOPP bestätigen"].tap()
        XCTAssertTrue(app.buttons["Weiter aufzeichnen"].waitForExistence(timeout: 5))
        shot("05-gestoppt")
        app.buttons["Weiter aufzeichnen"].tap()
        XCTAssertTrue(app.buttons["STOPP"].waitForExistence(timeout: 5), "Aufzeichnung läuft weiter")
        stop()

        tab("Aufzeichnungen")
        let row = app.buttons["recording"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons.matching(identifier: "recording").count, 1, "Weiter aufzeichnen: dieselbe Datei")
        // die Pause zwischen STOPP und „Weiter aufzeichnen“ steht ehrlich als Lücke da
        for part in ["Lücken", "noch nicht exportiert", "1 Marker", "Beispieldaten"] {
            XCTAssertTrue(row.label.contains(part), "\(part) fehlt in: \(row.label)")
        }
        shot("06-liste")

        row.tap()
        values("recordedTrace", atLeast: 390)
        shot("07-detail")
        // quer wischen blättert, hoch wischen scrollt die Seite, auch wenn der Finger auf der Kurve beginnt
        let trace = app.descendants(matching: .any)["recordedTrace"].firstMatch
        trace.swipeLeft()
        label("windowLabel", contains: "EKG 0:06")
        trace.swipeRight()
        label("windowLabel", contains: "EKG 0:00")
        let top = trace.frame.minY
        trace.swipeUp()
        XCTAssertLessThan(trace.frame.minY, top - 50, "die Seite scrollt nicht")
        app.swipeDown()
        app.buttons["marker1"].tap()
        app.buttons["Exportieren (EDF+ und CSV)"].tap()
        see("✓ Exportiert", timeout: 30)
        for end in [".edf", ".csv", ".ereignisse.csv", ".sha256"] { // die App bricht nur vor der Endung um
            let name = "_Beispiel\u{200B}" + end
            XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label ENDSWITH %@", name)).firstMatch.exists, "\(end) fehlt")
        }
        XCTAssertTrue(app.buttons["Teilen"].exists)
        app.swipeUp()
        shot("08-exportiert")

        app.buttons["Löschen"].tap()
        see("Schon exportiert", contains: true)
        shot("09-loeschen")
        XCTAssertTrue(app.buttons["Abbrechen"].waitForExistence(timeout: 3), "Rückweg muss sichtbar sein")
        app.buttons["Abbrechen"].tap()
        app.buttons["Löschen"].tap()
        app.buttons["Endgültig löschen"].tap()
        see("Noch keine Aufzeichnung.")
    }

    // MARK: Gurtverlust, Abbruch, Fehler

    func testStrapLossIsShownAndStaysAsGap() {
        launch("-reset", "-outage", "9-21")
        app.buttons["Verstanden"].tap()
        app.buttons["Aufzeichnung starten"].tap()
        label("headline", contains: "Kein Signal vom Gurt", timeout: 40)
        shot("10-gurt-weg")
        label("headline", contains: "Kontakt gut", timeout: 60)
        stop()
        tab("Aufzeichnungen")
        let row = app.buttons["recording"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(row.label.contains("Lücken"), row.label)
        row.tap()
        app.buttons["Weiter ›"].tap() // 6 bis 12 s: erst Signal, dann die Lücke
        label("windowLabel", contains: "EKG 0:06")
        shot("11-detail-luecke")
    }

    func testKilledWhileRecordingIsRecovered() {
        launch("-reset")
        app.buttons["Verstanden"].tap()
        app.buttons["Aufzeichnung starten"].tap()
        label("headline", contains: "Kontakt gut", timeout: 30)
        Thread.sleep(forTimeInterval: 6)
        app.terminate()

        launch()
        tab("Aufzeichnungen")
        let row = app.buttons["recording"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(row.label.contains("wiederhergestellt, Ende fehlt"), row.label)
        shot("12-liste-wiederhergestellt")
        row.tap()
        values("recordedTrace", atLeast: 390)
    }

    func testRunningRecordingIsLockedAndFailedExportLeavesNothing() {
        launch("-reset", "-exportFails", "-exportSeconds", "8")
        app.buttons["Verstanden"].tap()
        app.buttons["Aufzeichnung starten"].tap()
        label("headline", contains: "Kontakt gut", timeout: 30)
        tab("Aufzeichnungen")
        let row = app.buttons["recording"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(row.label.contains("läuft gerade"), row.label)
        row.tap()
        see("Export und Löschen gehen, sobald die Aufzeichnung beendet ist.")
        XCTAssertFalse(app.buttons["Löschen"].exists)
        shot("13-detail-laeuft")
        app.buttons["Zur Aufnahme"].tap()
        stop()

        tab("Aufzeichnungen") // steht noch auf der Detailseite
        see("✓ komplett · noch nicht exportiert")
        app.buttons["Exportieren (EDF+ und CSV)"].tap()
        see("Export läuft", contains: true)
        XCTAssertFalse(app.buttons["Löschen"].isEnabled, "nicht löschen, während exportiert wird")
        shot("14-export-laeuft")
        see("⚠ Export gescheitert", timeout: 20)
        XCTAssertTrue(app.buttons["Noch einmal versuchen"].exists)
        shot("15-export-gescheitert")
    }

    // MARK: Gurtwahl

    func testEmptyListAndStrapChoice() {
        launch("-reset", "-bt", "off")
        app.buttons["Verstanden"].tap()
        tab("Aufzeichnungen")
        see("Noch keine Aufzeichnung.")
        shot("16-liste-leer")
        app.buttons["Zur Aufnahme"].tap()
        app.buttons["Gurt wählen"].tap()
        see("Bluetooth ist aus.")
        shot("17-bluetooth-aus")

        for (state, text, name) in [("denied", "Die App darf Bluetooth nicht nutzen.", "18-bluetooth-verboten"),
                                    ("searching", "Suche läuft …", "19-suche"),
                                    ("none", "Kein Gurt gefunden.", "20-kein-gurt"),
                                    ("found", "Polar H10 9A3F2B21", "21-gurt-gefunden")] {
            app.terminate()
            launch("-bt", state)
            app.buttons["Gurt wählen"].tap()
            see(text)
            shot(name)
        }
        app.buttons["Verbinden"].tap()
        label("strapState", contains: "Polar H10 wird gesucht")
        see("✕ Kein Signal", timeout: 30)
        shot("22-h10-nicht-da")

        app.terminate()
        launch() // ohne -bt: die echte Suche; der Simulator hat kein Bluetooth
        label("strapState", contains: "Polar H10") // die Wahl bleibt
        app.buttons["Gurt wählen"].tap()
        see("Dieses Gerät hat kein Bluetooth.")
        app.swipeUp()
        app.buttons["Forschungs-EKG wählen"].tap()
        label("strapState", contains: "MIT-BIH bereit")
        see("● Kontakt gut", timeout: 30)
        shot("23-forschungs-ekg")
    }

    // MARK: Hilfen

    private func launch(_ args: String...) {
        app = XCUIApplication()
        app.launchArguments = args
        app.launch()
    }

    private func tab(_ name: String) {
        app.tabBars.buttons[name].tap()
    }

    /** STOPP zweimal, dann „Fertig“. */
    private func stop() {
        app.buttons["STOPP"].tap()
        app.buttons["STOPP bestätigen"].tap()
        app.buttons["Fertig"].tap()
        XCTAssertTrue(app.buttons["Aufzeichnung starten"].waitForExistence(timeout: 5))
    }

    private func see(_ text: String, contains: Bool = false, timeout: TimeInterval = 10,
                     file: StaticString = #filePath, line: UInt = #line) {
        let el = contains
            ? app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
            : app.staticTexts[text].firstMatch
        XCTAssertTrue(el.waitForExistence(timeout: timeout), "„\(text)“ fehlt", file: file, line: line)
    }

    private func label(_ id: String, contains: String, timeout: TimeInterval = 10,
                       file: StaticString = #filePath, line: UInt = #line) {
        let el = app.staticTexts[id].firstMatch
        let wait = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == true AND label CONTAINS %@", contains), object: el)
        XCTAssertEqual(XCTWaiter().wait(for: [wait], timeout: timeout), .completed,
                       "\(id) zeigt nicht „\(contains)“: \(el.exists ? el.label : "fehlt")", file: file, line: line)
    }

    /** Die Kurve [id] meldet, wie viele Werte sie zeichnet. */
    private func values(_ id: String, atLeast: Int, file: StaticString = #filePath, line: UInt = #line) {
        let el = app.descendants(matching: .any)[id].firstMatch
        XCTAssertTrue(el.waitForExistence(timeout: 10), "\(id) fehlt", file: file, line: line)
        let n = Int((el.value as? String ?? "").split(separator: " ").first ?? "") ?? 0
        XCTAssertGreaterThanOrEqual(n, atLeast, "zu wenig Werte in \(id)", file: file, line: line)
    }

    private func shot(_ name: String, prepare: () -> Void = {}) {
        guard let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] else { return }
        for look in ["hell", "dunkel"] {
            appearance(look)
            prepare()
            let url = URL(fileURLWithPath: dir).appendingPathComponent(look)
            try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
            let image = XCUIScreen.main.screenshot().image
            XCTAssertEqual(isDark(image), look == "dunkel", "\(name): Bild ist nicht \(look)")
            XCTAssertNoThrow(try image.pngData()?.write(to: url.appendingPathComponent("\(name).png")))
        }
        appearance("hell")
    }

    /** Seitenhintergrund am linken Rand auf halber Höhe: hell ist #F1F3F5, dunkel #000000 (hinter Dialogen grau). */
    private func isDark(_ image: UIImage) -> Bool {
        guard let cg = image.cgImage,
              let dot = cg.cropping(to: CGRect(x: 8, y: cg.height / 2, width: 1, height: 1)) else { return false }
        var p = [UInt8](repeating: 0, count: 4)
        let ctx = CGContext(data: &p, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        ctx?.draw(dot, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        return Int(p[0]) + Int(p[1]) + Int(p[2]) < 3 * 110
    }

    /** Signal an die App (nur Debug-Bau, siehe `DebugAppearance`). */
    private func appearance(_ look: String) {
        CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(),
                                             CFNotificationName("de.linolaske.ekg.\(look)" as CFString), nil, nil, true)
        Thread.sleep(forTimeInterval: 0.8)
    }
}
