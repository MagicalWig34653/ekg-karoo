import CoreBluetooth
import EkgCore
import Foundation

/**
 * iOS-Funkseite des Polar H10 (PMD); Zustand und Pakete in `H10Strap` aus dem gemeinsamen Kern. Nach der Doku
 * gebaut, am echten Gurt noch nicht geprüft.
 */
final class BleRadio: NSObject, H10Radio, CBCentralManagerDelegate, CBPeripheralDelegate {
    let id: UUID
    private(set) lazy var strap = H10Strap(radio: self)
    private let onData: @MainActor () -> Void
    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    private var wanted = false
    private var control: CBCharacteristic?
    private var data: CBCharacteristic?

    private static let service = CBUUID(string: PolarPmd.shared.SERVICE)
    private static let controlId = CBUUID(string: PolarPmd.shared.CONTROL)
    private static let dataId = CBUUID(string: PolarPmd.shared.DATA)
    private static let batteryService = CBUUID(string: "180F")
    private static let batteryLevel = CBUUID(string: "2A19")

    init(id: UUID, onData: @escaping @MainActor () -> Void) {
        self.id = id
        self.onData = onData
        super.init()
    }

    func open() -> Bool {
        wanted = true
        if central == nil { central = CBCentralManager(delegate: self, queue: .main) }
        switch central!.state {
        case .poweredOn: connect()
        case .poweredOff, .unauthorized, .unsupported: return false
        default: break // noch unbekannt: connect() folgt aus centralManagerDidUpdateState
        }
        return true
    }

    func close() {
        wanted = false
        if let p = peripheral { central?.cancelPeripheralConnection(p) }
        peripheral = nil
    }

    private func connect() {
        guard let p = central?.retrievePeripherals(withIdentifiers: [id]).first else { return }
        peripheral = p
        p.delegate = self
        central?.connect(p)
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn { if wanted { connect() } } else if peripheral != nil { strap.onLost() }
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        p.discoverServices([Self.service, Self.batteryService])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) { strap.onLost() }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        // Die Meldung zu einem selbst abgebrochenen Versuch kann nach dem neuen ankommen: dann läuft schon wieder einer
        guard p === peripheral, p.state == .disconnected else { return }
        strap.onLost()
        // Takt anstoßen: im Hintergrund hält iOS die App jetzt kurz wach, der Kern startet darin den neuen Versuch
        MainActor.assumeIsolated { onData() }
    }

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard p.services?.contains(where: { $0.uuid == Self.service }) == true else { return strap.onLost() }
        for s in p.services ?? [] {
            p.discoverCharacteristics(s.uuid == Self.service ? [Self.controlId, Self.dataId] : [Self.batteryLevel], for: s)
        }
    }

    // Reihenfolge: Steuerkanal abonnieren, Datenkanal abonnieren, dann EKG starten
    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        if s.uuid == Self.batteryService {
            if let c = s.characteristics?.first { p.readValue(for: c) }
            return
        }
        control = s.characteristics?.first { $0.uuid == Self.controlId }
        data = s.characteristics?.first { $0.uuid == Self.dataId }
        guard let control, data != nil else { return strap.onLost() }
        p.setNotifyValue(true, for: control)
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard error == nil else { return strap.onLost() }
        if c.uuid == Self.controlId, let data {
            p.setNotifyValue(true, for: data)
        } else if c.uuid == Self.dataId, let control {
            let start = PolarPmd.shared.START_ECG
            p.writeValue(Data((0..<start.size).map { UInt8(bitPattern: start.get(index: $0)) }), for: control, type: .withResponse)
        }
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        if error == nil { strap.onStreaming() } else { strap.onLost() }
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard error == nil, let value = c.value else { return }
        if c.uuid == Self.batteryLevel, let percent = value.first { strap.onBattery(percent: Int32(percent)) }
        guard c.uuid == Self.dataId else { return }
        let bytes = KotlinByteArray(size: Int32(value.count))
        for (i, b) in value.enumerated() { bytes.set(index: Int32(i), value: Int8(bitPattern: b)) }
        strap.onData(data: bytes, atMs: AppModel.now())
        MainActor.assumeIsolated { onData() }
    }
}

enum ScanState: Equatable {
    case off, denied, unsupported, searching, nothingFound, found
}

struct FoundStrap: Identifiable, Equatable {
    let id: UUID
    let name: String
}

/** Sucht Gurte für die Auswahlseite (Name „Polar H10 …“). */
@MainActor
final class StrapScanner: NSObject, ObservableObject, CBCentralManagerDelegate {
    @Published private(set) var state = ScanState.searching
    @Published private(set) var straps: [FoundStrap] = []
    private var central: CBCentralManager?
    private var timeout: Task<Void, Never>?
    private let fake: String?

    init(fake: String?) {
        self.fake = fake
        super.init()
    }

    func start() {
        straps = []
        state = .searching
        timeout?.cancel()
        if let fake { return pretend(fake) }
        if central == nil { central = CBCentralManager(delegate: self, queue: .main) } else { scan() }
    }

    func stop() {
        timeout?.cancel()
        if central?.state == .poweredOn { central?.stopScan() }
    }

    private func scan() {
        guard let central else { return }
        switch central.state {
        case .poweredOn:
            central.scanForPeripherals(withServices: nil)
            timeout = Task { [weak self] in
                try? await Task.sleep(for: .seconds(10))
                guard !Task.isCancelled, let self, self.straps.isEmpty else { return }
                self.state = .nothingFound
            }
        case .poweredOff: state = .off
        case .unauthorized: state = .denied
        case .unsupported: state = .unsupported
        default: break
        }
    }

    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated { scan() }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let name = (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? p.name ?? ""
        let id = p.identifier
        MainActor.assumeIsolated {
            guard name.hasPrefix("Polar H10"), !straps.contains(where: { $0.id == id }) else { return }
            straps.append(FoundStrap(id: id, name: name))
            state = .found
        }
    }

    /** Nur Debug-Bau (Startargument -bt): Zustände für die Bilder, die es im Simulator nicht gibt. */
    private func pretend(_ what: String) {
        switch what {
        case "off": state = .off
        case "denied": state = .denied
        case "none": state = .nothingFound
        case "found":
            straps = [FoundStrap(id: UUID(uuidString: "11111111-2222-3333-4444-555555555555")!, name: "Polar H10 9A3F2B21")]
            state = .found
        default: state = .searching
        }
    }
}
