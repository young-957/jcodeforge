import SwiftUI
import BridgeClient

/// Settings window with five panes: Providers, Defaults, Runtime, Appearance,
/// Security (design §5.10). API keys are read/written through Keychain, never
/// persisted in the settings file.
struct SettingsView: View {
    @Environment(AppState.self) private var state
    @State private var tab = 0

    var body: some View {
        TabView(selection: $tab) {
            ProvidersPane().tabItem { Label(state.tr("Providers"), systemImage: "key") }.tag(0)
            DefaultsPane().tabItem { Label(state.tr("Defaults"), systemImage: "slider.horizontal.3") }.tag(1)
            RuntimePane().tabItem { Label(state.tr("Runtime"), systemImage: "gear") }.tag(2)
            AppearancePane().tabItem { Label(state.tr("Appearance"), systemImage: "paintbrush") }.tag(3)
            SecurityPane().tabItem { Label(state.tr("Security"), systemImage: "lock.shield") }.tag(4)
        }
        .frame(width: 560, height: 460)
    }
}

// MARK: - Providers

private struct ProvidersPane: View {
    @Environment(AppState.self) private var state
    @State private var testMessage = ""
    @State private var testRequest: ProviderConfig?
    @State private var deleteRequest: ProviderConfig?
    @State private var credentialProviderID = ""
    @State private var replacementAPIKey = ""
    @State private var credentialRequest: CredentialRequest?

    private struct CredentialRequest: Identifiable, Sendable {
        let id = UUID()
        let provider: ProviderConfig
        let apiKey: String
    }

    var body: some View {
        @Bindable var state = state
        Form {
            Section(state.tr("Configured providers")) {
                if state.settings.providers.isEmpty {
                    Text(state.tr("No providers yet. Add one below.")).foregroundStyle(.secondary)
                }
                ForEach($state.settings.providers) { $provider in
                    HStack {
                        VStack(alignment: .leading) {
                            Text(provider.name).font(.headline)
                            Text("\(provider.provider) · \(provider.model)").font(.caption).foregroundStyle(.secondary)
                            Text(provider.baseUrl).font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                        }
                        Spacer()
                        Toggle(state.tr("Default"), isOn: isDefaultBinding(provider))
                        Button(state.tr("Test")) { testRequest = provider }
                        Button(role: .destructive) { deleteRequest = provider } label: { Image(systemName: "trash") }
                    }
                }
            }
            Section(state.tr("Add provider")) {
                AddProviderForm()
            }
            if !state.settings.providers.isEmpty {
                Section(state.tr("Update provider API key")) {
                    Picker(state.tr("Provider"), selection: $credentialProviderID) {
                        Text(state.tr("Select provider")).tag("")
                        ForEach(state.settings.providers) { provider in
                            Text(provider.name).tag(provider.id)
                        }
                    }
                    SecureField(state.tr("API key (stored in Keychain)"), text: $replacementAPIKey)
                    Button(state.tr("Save API key")) { queueCredentialUpdate() }
                        .disabled(
                            credentialProviderID.isEmpty
                                || replacementAPIKey.isEmpty
                                || credentialRequest != nil
                        )
                }
            }
            if !testMessage.isEmpty {
                Section { Text(testMessage).font(.caption).foregroundStyle(.secondary) }
            }
            if let credentialError = state.providerCredentialError {
                Section {
                    Text(credentialError).font(.caption).foregroundStyle(.red)
                }
            }
        }
        .formStyle(.grouped)
        .onChange(of: state.settings.providers.count) { _, _ in state.saveSettings() }
        .task(id: testRequest?.id) {
            guard let provider = testRequest else { return }
            await test(provider)
            if testRequest?.id == provider.id { testRequest = nil }
        }
        .task(id: deleteRequest?.id) {
            guard let provider = deleteRequest else { return }
            await state.deleteProvider(provider)
            if deleteRequest?.id == provider.id { deleteRequest = nil }
        }
        .task(id: credentialRequest?.id) {
            guard let request = credentialRequest else { return }
            if await state.updateProviderAPIKey(request.provider, apiKey: request.apiKey) {
                replacementAPIKey = ""
            }
            if credentialRequest?.id == request.id { credentialRequest = nil }
        }
    }

    private func isDefaultBinding(_ provider: ProviderConfig) -> Binding<Bool> {
        Binding(
            get: { state.settings.defaultProviderId == provider.id },
            set: { isDefault in
                if isDefault {
                    state.settings.defaultProviderId = provider.id
                    state.saveSettings()
                    state.reinitializeWithCurrentProvider()
                }
            }
        )
    }
    private func test(_ provider: ProviderConfig) async {
        testMessage = String(format: state.tr("Testing %@…"), provider.name)
        do {
            let models = try await state.bridge.listModels()
            testMessage = String(format: state.tr("Connected - %d model(s) listed."), models.count)
        } catch {
            testMessage = String(format: state.tr("Failed: %@"), error.localizedDescription)
        }
    }

    private func queueCredentialUpdate() {
        guard let provider = state.settings.providers.first(where: {
            $0.id == credentialProviderID
        }) else { return }
        credentialRequest = CredentialRequest(provider: provider, apiKey: replacementAPIKey)
    }
}

private struct AddProviderForm: View {
    @Environment(AppState.self) private var state
    @State private var name = ""
    @State private var provider = "anthropic"
    @State private var baseUrl = "https://ark.cn-beijing.volces.com/api/coding"
    @State private var authMode = "bearer"
    @State private var model = "doubao-seed-2.1-turbo"
    @State private var apiKey = ""
    @State private var addRequest: AddProviderRequest?

    private struct AddProviderRequest: Identifiable, Sendable {
        let id = UUID()
        let provider: ProviderConfig
        let apiKey: String
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            TextField(state.tr("Display name"), text: $name)
            Picker(state.tr("Protocol"), selection: $provider) {
                Text(state.tr("Anthropic-compatible")).tag("anthropic")
                Text(state.tr("OpenAI-compatible")).tag("openai")
            }
            TextField(state.tr("Base URL"), text: $baseUrl)
            if provider == "anthropic" {
                Picker(state.tr("Auth mode"), selection: $authMode) {
                    Text(state.tr("Bearer (auth token)")).tag("bearer")
                    Text(state.tr("x-api-key")).tag("api_key")
                }
            }
            TextField(state.tr("Default model"), text: $model)
            SecureField(state.tr("API key (stored in Keychain)"), text: $apiKey)
            HStack {
                Button(state.tr("Add")) { queueAdd() }
                    .disabled(name.isEmpty || apiKey.isEmpty || model.isEmpty || addRequest != nil)
                Button(state.tr("Volcengine Ark preset")) { presetArk() }
                Button(state.tr("Anthropic preset")) { presetAnthropic() }
            }
        }
        .task(id: addRequest?.id) {
            guard let request = addRequest else { return }
            if await state.addProvider(request.provider, apiKey: request.apiKey) {
                apiKey = ""
                name = ""
            }
            if addRequest?.id == request.id { addRequest = nil }
        }
    }
    private func presetArk() {
        name = "Volcengine Ark Coding"; provider = "anthropic"
        baseUrl = "https://ark.cn-beijing.volces.com/api/coding"; authMode = "bearer"; model = "doubao-seed-2.1-turbo"
    }
    private func presetAnthropic() {
        name = "Anthropic"; provider = "anthropic"
        baseUrl = "https://api.anthropic.com"; authMode = "api_key"; model = "claude-sonnet-5"
    }
    private func queueAdd() {
        let account = "provider-\(UUID().uuidString)"
        let providerConfig = ProviderConfig(
            name: name, provider: provider, baseUrl: baseUrl,
            authMode: provider == "anthropic" ? authMode : "api_key",
            apiVersion: "2023-06-01", model: model, keychainAccount: account
        )
        addRequest = AddProviderRequest(provider: providerConfig, apiKey: apiKey)
    }
}

// MARK: - Defaults

private struct DefaultsPane: View {
    @Environment(AppState.self) private var state
    var body: some View {
        @Bindable var state = state
        Form {
            Picker(state.tr("Default reasoning"), selection: $state.settings.defaultReasoning) {
                ForEach(["auto", "low", "medium", "high"], id: \.self) { Text($0.capitalized).tag($0) }
            }
            Toggle(state.tr("Show thinking by default"), isOn: $state.settings.defaultThinkingVisible)
            Picker(state.tr("Default permission mode"), selection: $state.settings.defaultPermissionMode) {
                Text(state.tr("Plan")).tag("plan"); Text(state.tr("Default")).tag("default")
                Text(state.tr("Accept edits")).tag("accept_edits"); Text(state.tr("Bypass")).tag("bypass")
            }
            Stepper(value: $state.settings.maxTurns, in: 1...100) {
                Text(String(format: state.tr("Max turns: %d"), state.settings.maxTurns))
            }
            Stepper(value: $state.settings.maxTokens, in: 256...65536, step: 256) {
                Text(String(format: state.tr("Max tokens: %d"), state.settings.maxTokens))
            }
        }
        .formStyle(.grouped)
        .onChange(of: state.settings.defaultReasoning) { _, _ in state.saveSettings() }
        .onChange(of: state.settings.defaultThinkingVisible) { _, _ in state.saveSettings() }
        .onChange(of: state.settings.defaultPermissionMode) { _, _ in state.saveSettings() }
        .onChange(of: state.settings.maxTurns) { _, _ in state.saveSettings() }
        .onChange(of: state.settings.maxTokens) { _, _ in state.saveSettings() }
    }
}

// MARK: - Runtime

private struct RuntimePane: View {
    @Environment(AppState.self) private var state
    @State private var diag: RuntimeSnapshot?
    @State private var diagnosticsRequest: UInt64 = 0
    var body: some View {
        Form {
            Section(state.tr("Java & Bridge")) {
                TextField(state.tr("Java path (blank = auto)"), text: javaBinding)
                TextField(state.tr("Bridge JAR path (blank = auto)"), text: jarBinding)
                if case .failed(let msg) = state.bootstrap { Text(msg).font(.caption).foregroundStyle(.red) }
                Button(state.tr("Restart bridge")) { state.restartBridge() }
            }
            Section(state.tr("Diagnostics")) {
                Button(state.tr("Run diagnostics")) { diagnosticsRequest &+= 1 }
                if let diag {
                    LabeledContent("Java", value: diag.java.available ? "✓ \(diag.java.version)" : state.tr("missing"))
                    LabeledContent("Git", value: diag.git.available ? "✓ \(diag.git.version)" : state.tr("missing"))
                    LabeledContent("ripgrep", value: diag.ripgrep.available ? "✓ \(diag.ripgrep.version)" : state.tr("not found"))
                }
            }
            Section(state.tr("Logs")) {
                Button(state.tr("Open Application Support")) { NSWorkspace.shared.open(Stores.supportDirectory) }
            }
        }
        .formStyle(.grouped)
        .task(id: diagnosticsRequest) {
            guard diagnosticsRequest > 0 else { return }
            diag = try? await state.bridge.diagnoseRuntime()
        }
    }
    private var javaBinding: Binding<String> {
        Binding(get: { state.settings.javaPath ?? "" }, set: { state.settings.javaPath = $0.isEmpty ? nil : $0; state.saveSettings() })
    }
    private var jarBinding: Binding<String> {
        Binding(get: { state.settings.jarPath ?? "" }, set: { state.settings.jarPath = $0.isEmpty ? nil : $0; state.saveSettings() })
    }
}

// MARK: - Appearance

private struct AppearancePane: View {
    @Environment(AppState.self) private var state
    var body: some View {
        @Bindable var state = state
        Form {
            Picker(state.tr("Appearance"), selection: $state.settings.appearance) {
                Text(state.tr("Follow system")).tag("system")
                Text(state.tr("Light")).tag("light")
                Text(state.tr("Dark")).tag("dark")
            }
            Picker(state.tr("Language"), selection: $state.settings.language) {
                ForEach(Language.allCases) { Text($0.label).tag($0) }
            }
            .onChange(of: state.settings.language) { _, _ in state.saveSettings() }
            Slider(value: $state.settings.fontSize, in: 11...18) { Text(state.tr("Font size")) }
            TextField(state.tr("Monospaced font"), text: $state.settings.monoFont)
        }
        .formStyle(.grouped)
        .onChange(of: state.settings.appearance) { _, _ in state.saveSettings() }
        .onChange(of: state.settings.fontSize) { _, _ in state.saveSettings() }
        .onChange(of: state.settings.monoFont) { _, _ in state.saveSettings() }
    }
}

// MARK: - Security

private struct SecurityPane: View {
    @Environment(AppState.self) private var state
    var body: some View {
        Form {
            Section(state.tr("Authorized project directories")) {
                ForEach(state.projects) { p in
                    Text(p.workspacePath).font(.caption)
                }
                if state.projects.isEmpty { Text(state.tr("None")).foregroundStyle(.secondary) }
            }
            Section(state.tr("Data")) {
                Button(state.tr("Reveal session logs in workspace")) {
                    if let p = state.selectedProject {
                        NSWorkspace.shared.open(URL(fileURLWithPath: p.workspacePath).appendingPathComponent(".jcodeforge/sessions"))
                    }
                }
            }
            Section {
                Label(state.tr("Bypass permission mode skips approval but keeps audit records in the session journal."), systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
            }
        }
        .formStyle(.grouped)
    }
}
