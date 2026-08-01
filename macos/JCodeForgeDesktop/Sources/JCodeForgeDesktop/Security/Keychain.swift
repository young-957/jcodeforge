import Foundation
import Security

/// Serialized, off-main-actor access to the macOS login Keychain.
/// Security framework calls may wait for user interaction on macOS, so every
/// operation is confined to this actor rather than blocking SwiftUI's actor.
enum Keychain {
    private static let store = Store()

    static func migrateLegacyCredentials() async {
        await store.migrateLegacyCredentials()
    }

    static func set(_ value: String, account: String) async -> Bool {
        await store.set(value, account: account)
    }

    static func get(account: String) async -> String? {
        await store.get(account: account)
    }

    static func delete(account: String) async -> Bool {
        await store.delete(account: account)
    }

    private actor Store {
        // v2 intentionally avoids legacy items whose per-binary ACL was created
        // by ad-hoc builds and can wait indefinitely for an authorization dialog.
        // The stable development signature owns all new items in this namespace.
        private let service = "dev.jcodeforge.desktop.providers.v2"

        private var legacyURL: URL {
            Stores.supportDirectory.appendingPathComponent("credentials.json")
        }

        func migrateLegacyCredentials() {
            let url = legacyURL
            guard let data = try? Data(contentsOf: url),
                  let entries = try? JSONDecoder().decode([String: String].self, from: data),
                  !entries.isEmpty else {
                return
            }

            guard entries.allSatisfy({ set($0.value, account: $0.key) }) else {
                // Keep the source file intact so a transient Keychain error
                // cannot destroy the only copy of a credential.
                return
            }
            try? FileManager.default.removeItem(at: url)
        }

        func set(_ value: String, account: String) -> Bool {
            guard let data = value.data(using: .utf8) else { return false }
            let query = itemQuery(account: account)
            let updateStatus = SecItemUpdate(
                query as CFDictionary,
                [kSecValueData as String: data] as CFDictionary
            )
            if updateStatus == errSecSuccess {
                return true
            }
            guard updateStatus == errSecItemNotFound else { return false }

            var attributes = query
            attributes[kSecValueData as String] = data
            return SecItemAdd(attributes as CFDictionary, nil) == errSecSuccess
        }

        func get(account: String) -> String? {
            var query = itemQuery(account: account)
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            var result: CFTypeRef?
            guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
                  let data = result as? Data else {
                return nil
            }
            return String(data: data, encoding: .utf8)
        }

        func delete(account: String) -> Bool {
            let status = SecItemDelete(itemQuery(account: account) as CFDictionary)
            return status == errSecSuccess || status == errSecItemNotFound
        }

        private func itemQuery(account: String) -> [String: Any] {
            [
                kSecClass as String: kSecClassGenericPassword,
                kSecAttrService as String: service,
                kSecAttrAccount as String: account
            ]
        }
    }
}
