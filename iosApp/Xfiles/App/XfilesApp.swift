import SwiftUI
import LocalAuthentication
import UIKit

@main
@MainActor
struct XfilesApp: App {
    @State private var library = LibraryModel()
    @AppStorage("xfiles.appearance") private var appearance = Appearance.system

    init() {
        Task.detached(priority: .background) { OutputFiles.sweepStale() }
    }

    var body: some Scene {
        WindowGroup {
            LibraryScreen(model: library, appearance: $appearance)
                .preferredColorScheme(appearance.scheme)
                .modifier(PrivacyShield())
        }
    }
}

enum Appearance: String, CaseIterable, Identifiable {
    case system, light, dark

    var id: Self { self }
    var scheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
}

// A window above the scene also covers sheets and full-screen readers without unloading them.
private struct PrivacyShield: ViewModifier {
    @AppStorage("xfiles.lock") private var enabled = false
    @Environment(\.scenePhase) private var phase
    @State private var unlocked = !UserDefaults.standard.bool(forKey: "xfiles.lock")
    @State private var shield: UIWindow?
    @State private var authentication: LAContext?
    @State private var autoUnlock = true
    @State private var previousWindow: UIWindow?

    func body(content: Content) -> some View {
        ZStack {
            content
                .opacity(enabled && !unlocked ? 0 : 1)
                .disabled(enabled && !unlocked)
                .accessibilityHidden(enabled && !unlocked)
            if enabled && !unlocked { Button("Unlock Xfiles", action: unlock) }
        }
        .onChange(of: phase, initial: true) { _, state in
            guard enabled else { return }
            if state == .active {
                if unlocked {
                    uncover()
                } else {
                    cover()
                    if autoUnlock { unlock() }
                }
            } else {
                cover()
                if state == .background {
                    authentication?.invalidate()
                    authentication = nil
                    unlocked = false
                    autoUnlock = true
                }
            }
        }
        .onChange(of: enabled) { _, value in
            if !value { unlocked = true; uncover() }
        }
    }

    private func cover() {
        guard shield == nil,
              let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene })
                .first(where: { $0.windows.contains(where: \.isKeyWindow) }) else { return }
        previousWindow = scene.windows.first(where: \.isKeyWindow)
        let window = UIWindow(windowScene: scene)
        window.windowLevel = UIWindow.Level(rawValue: UIWindow.Level.alert.rawValue + 1)
        window.rootViewController = UIHostingController(rootView:
            Button("Unlock Xfiles", action: unlock).buttonStyle(.borderedProminent)
                .frame(maxWidth: .infinity, maxHeight: .infinity).background(Color(uiColor: .systemBackground)))
        window.makeKeyAndVisible()
        shield = window
    }

    private func uncover() {
        shield?.isHidden = true
        shield?.rootViewController = nil
        shield = nil
        previousWindow?.makeKey()
        previousWindow = nil
    }

    private func unlock() {
        guard authentication == nil, UIApplication.shared.applicationState == .active else { return }
        autoUnlock = false
        let context = LAContext()
        authentication = context
        Task { @MainActor in
            let ok = try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: "Unlock Xfiles")
            guard authentication === context else { return }
            authentication = nil
            if ok == true { unlocked = true; uncover() }
        }
    }
}

struct SettingsScreen: View {
    @AppStorage("xfiles.lock") private var appLock = false
    @AppStorage("xfiles.haptics") private var haptics = true
    @State private var verifying = false
    @State private var lockError: String?
    @Binding var appearance: Appearance

    var body: some View {
        NavigationStack {
            Form {
                Section("Privacy") {
                    Toggle("App lock", isOn: Binding(get: { appLock }, set: { value in
                        verifying = true
                        lockError = nil
                        Task { @MainActor in
                            defer { verifying = false }
                            do {
                                if try await LAContext().evaluatePolicy(.deviceOwnerAuthentication,
                                    localizedReason: value ? "Enable app lock" : "Disable app lock") {
                                    appLock = value
                                }
                            } catch { lockError = error.localizedDescription }
                        }
                    })).disabled(verifying)
                    Text(lockError ?? "Use Face ID, Touch ID or your device passcode when returning to Xfiles.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                .listRowBackground(Rectangle().fill(.regularMaterial))
                Section("Appearance") {
                    Picker("Theme", selection: $appearance) {
                        ForEach(Appearance.allCases) { theme in
                            Text(theme.rawValue.capitalized).tag(theme)
                        }
                    }
                    .pickerStyle(.segmented)
                    Toggle("Haptics", isOn: $haptics)
                }
                .listRowBackground(Rectangle().fill(.regularMaterial))
                Section("About") {
                    LabeledContent("App", value: "Xfiles")
                    LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—")
                    Text("Imported files are stored in Xfiles for offline access.")
                        .foregroundStyle(.secondary)
                    if let source = URL(string: "https://github.com/kishore-bot/X-Files") {
                        Link("Source code", destination: source)
                    }
                }
                .listRowBackground(Rectangle().fill(.regularMaterial))
            }
            .glassList()
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}
