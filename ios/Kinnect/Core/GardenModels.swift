import Foundation

enum GardenGame: String, Codable, CaseIterable, Identifiable {
    case farm
    case skyGarden = "sky-garden"

    var id: String { rawValue }
    var title: String { self == .farm ? "Nông Trại" : "Khu Vườn Trên Mây" }
    var icon: String { self == .farm ? "leaf.fill" : "cloud.fill" }
    var starterCrop: String { self == .farm ? "radish" : "cloudberry" }
}

struct GardenVisitLink {
    let game: GardenGame
    let userId: String

    static func validUserId(_ userId: String) -> Bool {
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
        return (1...96).contains(userId.utf8.count) && userId.unicodeScalars.allSatisfy(allowed.contains)
    }

    init?(link: String, origin: String) {
        guard let components = URLComponents(string: link.trimmingCharacters(in: .whitespacesAndNewlines)),
              let server = URLComponents(string: origin) else { return nil }
        let path = components.percentEncodedPath.split(separator: "/")
        let gameId: String
        if components.scheme == "kinnect", components.host == "games", path.count == 1 {
            gameId = String(path[0])
        } else if path.count == 2, path[0] == "games", components.path.hasPrefix("/") {
            if components.scheme != nil || components.host != nil {
                guard let host = components.host, let serverHost = server.host,
                      host.caseInsensitiveCompare(serverHost) == .orderedSame,
                      components.scheme == server.scheme, components.port == server.port,
                      components.user == nil, components.password == nil else { return nil }
            }
            gameId = String(path[1])
        } else { return nil }
        let ids = components.queryItems?.filter { $0.name == "visit" } ?? []
        guard let game = GardenGame(rawValue: gameId), ids.count == 1,
              let userId = ids.first?.value, Self.validUserId(userId) else { return nil }
        self.game = game
        self.userId = userId
    }
}

struct GardenPrivacy: Codable {
    var allowFriendVisit: Bool
    var allowFriendHelpHarvest: Bool
    var gardenPushEnabled: Bool?
}

struct GardenAssistance: Codable {
    let points: Int
    let todayPoints: Int
    let dailyLimit: Int?
    let dailyCap: Int?

    var cap: Int? { dailyLimit ?? dailyCap }
    var remaining: Int? { cap.map { max(0, $0 - todayPoints) } }
    var label: String? {
        guard let remaining, let cap else { return nil }
        return "Lượt trợ giúp còn lại hôm nay: \(remaining)/\(cap) (UTC)"
    }
}

struct GardenSnapshot: Codable {
    let gameId: GardenGame
    let userId: String?
    let version: Int64?
    private let reportedRevision: Int64?
    let serverNowMs: Int64
    let slots: [GardenSlot]
    let inventory: [GardenItem]?
    let xp: Int64?
    let seedShop: [GardenSeed]?
    let stations: GardenStations?
    let orders: [GardenOrder]?
    let tiers: [GardenTier]?
    let bugBonusYield: Int?
    let visited: Bool?
    let privacy: GardenPrivacy?
    let assistance: GardenAssistance?
    let allowFriendHelpHarvest: Bool?

    enum CodingKeys: String, CodingKey {
        case gameId, userId, version, serverNowMs, slots, inventory, xp
        case seedShop, stations, orders, tiers, bugBonusYield, visited
        case privacy, assistance, allowFriendHelpHarvest
        case reportedRevision = "revision"
    }

    var revision: Int64 { reportedRevision ?? version ?? -1 }

    var milestones: [GardenMilestone] {
        var result: [GardenMilestone] = [.firstHarvest]
        if (assistance?.points ?? 0) > 0 { result.append(.firstHelp) }
        if orders?.contains(where: { $0.fulfilled == true }) == true { result.append(.firstOrder) }
        if gameId == .skyGarden, slots.contains(where: { $0.id == 3 }) { result.append(.skyTierTwo) }
        return result
    }

    func quantity(_ itemId: String) -> Int64 {
        inventory?.first(where: { $0.itemId == itemId })?.quantity ?? 0
    }
}

enum GardenMilestone: String, Identifiable {
    case firstHarvest = "first_harvest"
    case firstHelp = "first_help"
    case firstOrder = "first_order"
    case skyTierTwo = "sky_tier_2"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .firstHarvest: return "Vụ thu hoạch đầu tiên"
        case .firstHelp: return "Lần đầu giúp bạn bè"
        case .firstOrder: return "Đơn hàng đầu tiên"
        case .skyTierTwo: return "Tầng mây thứ hai"
        }
    }
}

struct GardenSlot: Codable, Identifiable {
    let slotId: Int
    let tier: Int?
    let job: GardenJob?
    let pot: GardenPot?

    var id: Int { slotId }
}

struct GardenJob: Codable {
    let jobId: String
    let kind: String?
    let cropId: String
    let plantedAtMs: Int64
    let readyAtMs: Int64
    let wateredAtMs: Int64?
    let hasBug: Bool?
    let bugCaught: Bool?
}

struct GardenItem: Codable, Identifiable {
    let itemId: String
    let quantity: Int64

    var id: String { itemId }
    var name: String { Self.name(for: itemId) }

    static func name(for itemId: String) -> String {
        if itemId.hasPrefix("seed:") { return "Hạt giống \(cropName(String(itemId.dropFirst(5))))" }
        if itemId.hasPrefix("crop:") { return cropName(String(itemId.dropFirst(5))) }
        switch itemId {
        case "gold": return "Vàng trong game"
        case "xp": return "Kinh nghiệm"
        case "animal:egg": return "Trứng gà"
        case "product:vegetable_soup": return "Súp rau củ"
        default: return itemId
        }
    }

    static func cropName(_ cropId: String) -> String {
        switch cropId {
        case "radish": return "Củ cải"
        case "carrot": return "Cà rốt"
        case "corn": return "Bắp"
        case "cloudberry": return "Quả mây"
        default: return cropId
        }
    }
}

struct GardenPot: Codable {
    let level: Int?
    let quality: String
    let qualityLabel: String?
    let effectLabel: String?
    let growthPercent: Int?
    let bonusYield: Int?
    let canUpgrade: Bool?
    let upgradeCostGold: Int64?
}

struct GardenTier: Codable, Identifiable {
    let tier: Int
    let name: String?
    let slotIds: [Int]?
    let costGold: Int64?
    let unlocked: Bool
    let canUnlock: Bool?

    var id: Int { tier }
}

struct GardenSeed: Codable, Identifiable {
    let cropId: String
    let name: String?
    let growthMs: Int64?
    let harvestGold: Int64?
    let priceGold: Int64

    var id: String { cropId }
}

struct GardenStations: Codable {
    let animal: GardenStation?
    let craft: GardenStation?
}

struct GardenStation: Codable, Identifiable {
    let slotId: Int
    let id: String
    let name: String
    let growthMs: Int64
    let inputs: [GardenItem]
    let outputs: [GardenItem]
    let job: GardenJob?
}

struct GardenOrder: Codable, Identifiable {
    struct Item: Codable, Identifiable {
        let cropId: String?
        let itemId: String?
        let quantity: Int64

        var id: String { itemId ?? "crop:\(cropId ?? "")" }
    }

    let orderId: String
    let name: String?
    let items: [Item]
    let rewardGold: Int64
    let rewardXp: Int64?
    let fulfilled: Bool
    let canFulfill: Bool

    var id: String { orderId }
}

struct GardenLeaderboard: Codable {
    struct Entry: Codable, Identifiable {
        let rank: Int
        let userId: String
        let name: String?
        let score: Int64

        var id: String { userId }
    }

    let gameId: GardenGame
    let scope: String
    let serverNowMs: Int64
    let weekStartMs: Int64
    let entries: [Entry]
}

struct GardenFriends: Codable {
    struct Friend: Codable, Identifiable {
        let id: String
        let name: String?
        let username: String?

        var displayName: String {
            if let name, !name.isEmpty { return name }
            if let username, !username.isEmpty { return username }
            return id
        }
    }

    let users: [Friend]
}

struct GardenServerClock {
    private let uptime: () -> TimeInterval
    private var anchor: (serverMs: Int64, uptime: TimeInterval)?

    init(uptime: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime }) {
        self.uptime = uptime
    }

    mutating func sync(serverNowMs: Int64) {
        let sample = uptime()
        // A replay can carry an older timestamp. Keep the running estimate monotonic.
        if let current = estimate(at: sample), current >= serverNowMs { return }
        anchor = (serverNowMs, sample)
    }

    var nowMs: Int64? { estimate(at: uptime()) }

    func remainingMs(until readyAtMs: Int64) -> Int64? {
        nowMs.map { max(0, readyAtMs - $0) }
    }

    private func estimate(at uptime: TimeInterval) -> Int64? {
        guard let anchor else { return nil }
        return anchor.serverMs + Int64(max(0, uptime - anchor.uptime) * 1_000)
    }
}

/// Keep the whole command for a transport retry so both its UUID and payload stay fixed.
struct GardenCommand: Encodable {
    enum Action: String, Encodable {
        case plant, water, harvest
        case buySeed = "buy_seed"
        case feedAnimal = "feed_animal"
        case collectAnimal = "collect_animal"
        case startCraft = "start_craft"
        case collectCraft = "collect_craft"
        case fulfillOrder = "fulfill_order"
        case catchBug = "catch_bug"
        case unlockTier = "unlock_tier"
        case upgradePot = "upgrade_pot"
        case waterFriend = "water_friend"
        case catchBugFriend = "catch_bug_friend"
        case harvestFriend = "harvest_friend"
        case updatePrivacy = "update_privacy"
    }

    let requestId = UUID().uuidString
    let action: Action
    let slotId: Int?
    let cropId: String?
    let jobId: String?
    let orderId: String?
    let tier: Int?
    let targetUserId: String?
    let allowFriendVisit: Bool?
    let allowFriendHelpHarvest: Bool?
    let gardenPushEnabled: Bool?

    init(_ action: Action, slotId: Int? = nil, cropId: String? = nil, jobId: String? = nil,
         orderId: String? = nil, tier: Int? = nil, targetUserId: String? = nil,
         privacy: GardenPrivacy? = nil) {
        self.action = action
        self.slotId = slotId
        self.cropId = cropId
        self.jobId = jobId
        self.orderId = orderId
        self.tier = tier
        self.targetUserId = targetUserId
        allowFriendVisit = privacy?.allowFriendVisit
        allowFriendHelpHarvest = privacy?.allowFriendHelpHarvest
        gardenPushEnabled = privacy?.gardenPushEnabled
    }
}
