import Foundation

struct GardenApiClient {
    let game: GardenGame
    private let api = KinnectAPIClient.shared

    private var base: String { "/api/games/gardens/\(game.rawValue)" }
    var origin: String { api.baseURL }

    func me() async throws -> GardenSnapshot {
        try await snapshot(path: base + "/me")
    }

    func action(_ command: GardenCommand, origin: String) async throws -> GardenSnapshot {
        let data = try JSONEncoder().encode(command)
        guard let body = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ResponseError.invalidData
        }
        // Reuse the app's transport and cookie jar. A retry must target the original store.
        return try await snapshot(path: base + "/actions", method: "POST", body: body, origin: origin)
    }

    func leaderboard() async throws -> GardenLeaderboard {
        let result: GardenLeaderboard = try await request(path: base + "/leaderboard?scope=friends")
        guard result.gameId == game, result.scope == "friends" else { throw ResponseError.invalidData }
        return result
    }

    func friends() async throws -> [GardenFriends.Friend] {
        let result: GardenFriends = try await request(path: "/api/friends")
        return result.users
    }

    func friend(_ userId: String) async throws -> GardenSnapshot {
        try await snapshot(path: friendPath(userId), owner: userId)
    }

    func visit(_ userId: String) async throws -> GardenSnapshot {
        try await snapshot(path: friendPath(userId) + "/visit", method: "POST", body: [:], owner: userId)
    }

    private func friendPath(_ userId: String) throws -> String {
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
        guard (1...96).contains(userId.utf8.count), userId.unicodeScalars.allSatisfy(allowed.contains) else {
            throw KinnectAPIError.invalidURL
        }
        return base + "/friends/" + userId
    }

    private func snapshot(path: String, method: String = "GET", body: [String: Any]? = nil,
                          owner: String? = nil, origin: String? = nil) async throws -> GardenSnapshot {
        let result: GardenSnapshot = try await request(path: path, method: method, body: body, origin: origin)
        guard result.gameId == game, result.revision >= 0, result.serverNowMs >= 0,
              result.userId == owner || owner == nil else { throw ResponseError.invalidData }
        return result
    }

    private func request<T: Decodable>(path: String, method: String = "GET", body: [String: Any]? = nil,
                                       origin: String? = nil) async throws -> T {
        let json = try await api.request(method: method, path: path, body: body, expectedOrigin: origin)
        do {
            return try JSONDecoder().decode(T.self, from: JSONSerialization.data(withJSONObject: json))
        } catch {
            throw ResponseError.invalidData
        }
    }

    private enum ResponseError: LocalizedError {
        case invalidData

        var errorDescription: String? { "Dữ liệu khu vườn chưa hợp lệ. Vui lòng thử lại." }
    }
}
