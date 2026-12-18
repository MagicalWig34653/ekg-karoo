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
        shot("04-stopp-bestaetigen")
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
        for part in ["komplett", "noch nicht exportiert", "1 Marker", "Beispieldaten"] {
            XCTAssertTrue(row.label.contains(part), "\(part) fehlt in: \(row.label)")
        }
        shot("06-liste")

        row.tap()
        values("recordedTrace", atLeast: 390)
        shot("07-detail")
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
        app.buttons["Endgültig löschen"].tap()
        see("Noch keine Aufzeichnung.")
    }

    // MARK: Gurtverlust, Abbruch, Fehler

    func testStrapLossIsShownAndStaysAsGap() {
        launch("-reset", "-outage", "12-24")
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
        app.buttons["Weiter ›"].tap()
        app.buttons["Weiter ›"].tap()
        label("windowLabel", contains: "EKG ")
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
        launch("-reset", "-exportFails", "-exportSeconds", "4")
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
        app.buttons["Exportieren (EDF+ und CSV)"].tap()
        see("Export läuft", contains: true)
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

    private func shot(_ name: String) {
        guard let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] else { return }
        for (look, folder) in [(XCUIDevice.Appearance.light, "hell"), (.dark, "dunkel")] {
            XCUIDevice.shared.appearance = look
            Thread.sleep(forTimeInterval: 0.8)
            let url = URL(fileURLWithPath: dir).appendingPathComponent(folder)
            try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
            XCTAssertNoThrow(try XCUIScreen.main.screenshot().pngRepresentation.write(to: url.appendingPathComponent("\(name).png")))
        }
        XCUIDevice.shared.appearance = .light
    }
}
