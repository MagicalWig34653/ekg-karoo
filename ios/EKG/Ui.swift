import SwiftUI

/** Dieselben Farben wie am Karoo (colors.xml unter app/src/main/res). */
enum Palette {
    private static func dynamic(_ light: UInt32, _ dark: UInt32) -> Color {
        Color(uiColor: UIColor { trait in
            let v = trait.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255,
                           blue: CGFloat(v & 0xFF) / 255, alpha: 1)
        })
    }

    static let background = dynamic(0xF1F3F5, 0x000000)
    static let card = dynamic(0xFFFFFF, 0x171B20)
    static let text = dynamic(0x101418, 0xF2F4F7)
    static let muted = dynamic(0x4F5963, 0xAAB4BF)
    static let line = dynamic(0xC3CAD2, 0x3A424C)
    static let primary = dynamic(0x1161C4, 0x4C9BFF)
    static let onPrimary = dynamic(0xFFFFFF, 0x001B3A)
    static let secondary = dynamic(0xE6EAEF, 0x2A3038)
    static let good = dynamic(0x0F7A40, 0x4CD38A)
    static let warn = dynamic(0x965A00, 0xFFB84D)
    static let danger = dynamic(0xBC2A22, 0xFF7B72)
}

let notMedical = "Kein Medizinprodukt. Keine Diagnose, kein Ersatz für ärztliche Untersuchung. Bei Beschwerden zum Arzt."

struct NotMedical: View {
    var body: some View {
        Text(notMedical).font(.footnote).foregroundStyle(Palette.muted)
            .multilineTextAlignment(.center).frame(maxWidth: .infinity)
    }
}

struct Card<Content: View>: View {
    var accent: Color?
    @ViewBuilder var content: Content

    init(accent: Color? = nil, @ViewBuilder content: () -> Content) {
        self.accent = accent
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(Palette.card, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(accent ?? .clear, lineWidth: 2))
    }
}

struct FilledButtonStyle: ButtonStyle {
    let background: Color
    let foreground: Color
    var height: CGFloat = 52

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .frame(maxWidth: .infinity, minHeight: height)
            .padding(.horizontal, 8)
            .foregroundStyle(foreground)
            .background(background.opacity(configuration.isPressed ? 0.7 : 1), in: RoundedRectangle(cornerRadius: 14))
    }
}

struct PrimaryButton: View {
    let title: String
    var height: CGFloat = 52
    let action: () -> Void

    init(_ title: String, height: CGFloat = 52, action: @escaping () -> Void) {
        self.title = title
        self.height = height
        self.action = action
    }

    var body: some View {
        Button(title, action: action)
            .buttonStyle(FilledButtonStyle(background: Palette.primary, foreground: Palette.onPrimary, height: height))
    }
}

struct SecondaryButton: View {
    let title: String
    var color: Color = Palette.text
    var height: CGFloat = 52
    let action: () -> Void

    init(_ title: String, color: Color = Palette.text, height: CGFloat = 52, action: @escaping () -> Void) {
        self.title = title
        self.color = color
        self.height = height
        self.action = action
    }

    var body: some View {
        Button(title, action: action)
            .buttonStyle(FilledButtonStyle(background: Palette.secondary, foreground: color, height: height))
    }
}

struct Pair: View {
    let label: String
    let value: String
    var color: Color = Palette.text

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(label).foregroundStyle(Palette.muted)
            Spacer()
            Text(value).foregroundStyle(color).multilineTextAlignment(.trailing)
        }
        .font(.subheadline)
        .accessibilityElement(children: .combine)
    }
}

extension Date {
    /** `18.12.2026 · 14:02` wie in den Mockups. */
    var short: String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "de_DE")
        f.dateFormat = "d.M.yyyy · HH:mm"
        return f.string(from: self)
    }
}
