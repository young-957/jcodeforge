import Testing
@testable import JCodeForgeDesktop

@Suite struct ProviderPresetTests {
    @Test
    func deepSeekPresetUsesTheCurrentOfficialAPIContract() {
        let preset = ProviderPreset.deepSeek

        #expect(preset.name == "DeepSeek")
        #expect(preset.provider == "deepseek")
        #expect(preset.baseURL == "https://api.deepseek.com")
        #expect(preset.authMode == "api_key")
        #expect(preset.model == "deepseek-v4-flash")
    }
}
