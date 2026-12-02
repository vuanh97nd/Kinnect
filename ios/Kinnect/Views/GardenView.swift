import SwiftUI

struct GardenGamesView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var games: [GardenGame] = []
    @State private var selected: GardenGame?
    @State private var isLoading = true
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    if isLoading {
                        ProgressView("Đang tải trò chơi")
                    } else if games.isEmpty && errorMessage == nil {
                        Text("Chưa có trò chơi nào được mở.")
                    }
                    ForEach(games) { game in
                        Button {
                            selected = game
                        } label: {
                            HStack(spacing: 14) {
                                Image(systemName: game.icon)
                                    .font(.title2)
                                    .foregroundStyle(KinnectTheme.accentBright)
                                    .accessibilityHidden(true)
                                Text(game.title).font(.headline)
                                Spacer()
                                Image(systemName: "chevron.right").accessibilityHidden(true)
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                            .kinnectCard()
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(game.title)
                        .accessibilityHint("Mở khu vườn của bạn")
                    }
                    if let errorMessage {
                        Text(errorMessage).foregroundStyle(KinnectTheme.danger)
                        Button("Tải lại") { Task { await loadGames() } }
                            .accessibilityHint("Kiểm tra trò chơi đang mở")
                    }
                }
                .padding()
            }
            .background(KinnectTheme.background)
            .navigationTitle("Trò chơi")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Đóng") { dismiss() }
                        .accessibilityHint("Về màn hình Tài khoản")
                }
            }
            .fullScreenCover(item: $selected) { game in
                GardenView(game: game)
            }
            .task { await loadGames() }
            .refreshable { await loadGames() }
        }
        .tint(KinnectTheme.accentBright)
    }

    @MainActor private func loadGames() async {
        isLoading = true
        defer { isLoading = false }
        var active: [GardenGame] = []
        var failure: String?
        for game in GardenGame.allCases {
            do {
                // This endpoint follows the game flag without creating a garden profile.
                _ = try await GardenApiClient(game: game).leaderboard()
                active.append(game)
            } catch KinnectAPIError.serverError(status: 404, message: _) {
                continue
            } catch {
                failure = error.localizedDescription
            }
        }
        guard !Task.isCancelled else { return }
        games = active
        errorMessage = failure
    }
}

@MainActor
private final class GardenState: ObservableObject {
    private struct Pending {
        let command: GardenCommand
        let origin: String
        let accountId: String
    }

    let api: GardenApiClient
    @Published private(set) var snapshot: GardenSnapshot?
    @Published private(set) var clock = GardenServerClock()
    @Published private(set) var isLoading = false
    @Published private(set) var isSubmitting = false
    @Published private(set) var errorMessage: String?
    @Published private var pending: Pending?
    private var origin: String?
    private var accountId: String?

    init(game: GardenGame) {
        api = GardenApiClient(game: game)
    }

    var canRetry: Bool { pending != nil && !isSubmitting }
    var canAct: Bool { !isLoading && !isSubmitting && pending == nil }

    func reload() async {
        guard !isLoading, !isSubmitting else { return }
        isLoading = true
        let accountId = KinnectAPIClient.shared.currentAccountId
        defer { isLoading = false }
        do {
            let result = try await api.me()
            guard !Task.isCancelled, accountId == KinnectAPIClient.shared.currentAccountId else { return }
            apply(result, from: api.origin, accountId: accountId)
            if pending == nil { errorMessage = nil }
        } catch KinnectAPIError.serverError(status: 404, message: let message) {
            guard !Task.isCancelled else { return }
            pending = nil
            snapshot = nil
            errorMessage = message
        } catch {
            if !Task.isCancelled { errorMessage = error.localizedDescription }
        }
    }

    func send(_ command: GardenCommand) async {
        guard canAct, let origin else { return }
        guard let accountId, accountId == KinnectAPIClient.shared.currentAccountId else {
            snapshot = nil
            await reload()
            return
        }
        pending = Pending(command: command, origin: origin, accountId: accountId)
        await submit(isRetry: false)
    }

    func retry() async {
        await submit(isRetry: true)
    }

    private func submit(isRetry: Bool) async {
        guard !isLoading, !isSubmitting, let pending else { return }
        guard pending.accountId == KinnectAPIClient.shared.currentAccountId, pending.origin == api.origin else {
            self.pending = nil
            snapshot = nil
            await reload()
            return
        }
        isSubmitting = true
        errorMessage = nil
        var shouldReload = isRetry
        do {
            let result = try await api.action(pending.command, origin: pending.origin)
            if pending.accountId == KinnectAPIClient.shared.currentAccountId {
                apply(result, from: pending.origin, accountId: pending.accountId)
            }
            self.pending = nil
        } catch KinnectAPIError.serverError(let status, let message) where (400..<500).contains(status) {
            self.pending = nil
            errorMessage = message
            shouldReload = status == 409
        } catch KinnectAPIError.unauthorized {
            self.pending = nil
            errorMessage = KinnectAPIError.unauthorized.localizedDescription
        } catch {
            errorMessage = error.localizedDescription
            shouldReload = false
        }
        isSubmitting = false
        if shouldReload {
            let commandError = errorMessage
            await reload()
            if let commandError { errorMessage = commandError }
        }
    }

    private func apply(_ result: GardenSnapshot, from origin: String, accountId: String) {
        if self.origin != origin || self.accountId != accountId {
            clock = GardenServerClock()
        } else if let snapshot, result.revision < snapshot.revision {
            return
        }
        clock.sync(serverNowMs: result.serverNowMs)
        snapshot = result
        self.origin = origin
        self.accountId = accountId
    }
}

@MainActor
struct GardenView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @StateObject private var state: GardenState
    @State private var panel: Panel?
    @State private var isVisible = false
    @Namespace private var panelSpace

    private let game: GardenGame

    init(game: GardenGame) {
        self.game = game
        _state = StateObject(wrappedValue: GardenState(game: game))
    }

    private enum Panel: Identifiable {
        case slot(Int)
        case station(Int)
        case inventory, orders, friends, leaderboard

        var id: String {
            switch self {
            case .slot(let id): return "slot-\(id)"
            case .station(let id): return "station-\(id)"
            case .inventory: return "inventory"
            case .orders: return "orders"
            case .friends: return "friends"
            case .leaderboard: return "leaderboard"
            }
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let snapshot = state.snapshot {
                    summary(snapshot)
                    status
                    GardenBoard(
                        snapshot: snapshot, clock: state.clock,
                        timersEnabled: isVisible && scenePhase == .active && panel == nil,
                        canAct: state.canAct, openSlot: { panel = .slot($0) },
                        openStation: { panel = .station($0) }, send: send
                    )
                    .refreshable { await state.reload() }
                } else {
                    Spacer()
                    if state.errorMessage == nil || state.isLoading {
                        ProgressView("Đang tải khu vườn")
                    } else {
                        status
                        Button("Tải lại") { Task { await state.reload() } }
                            .buttonStyle(.borderedProminent)
                            .accessibilityHint("Tải trạng thái khu vườn từ máy chủ")
                    }
                    Spacer()
                }
            }
            .background(KinnectTheme.background.ignoresSafeArea())
            .navigationTitle(game.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Trò chơi") { dismiss() }
                        .accessibilityHint("Về danh sách trò chơi")
                }
                if state.snapshot != nil {
                    ToolbarItem(placement: .primaryAction) {
                        gardenMenu
                    }
                }
            }
        }
        .tint(KinnectTheme.accentBright)
        .transaction { if reduceMotion { $0.disablesAnimations = true } }
        .onAppear { isVisible = true }
        .onDisappear { isVisible = false }
        .task { await state.reload() }
        .onChange(of: scenePhase) { phase in
            if phase == .active { Task { await state.reload() } }
        }
        .sheet(item: $panel) { selection in
            panelView(selection)
                .tint(KinnectTheme.accentBright)
                .transaction { if reduceMotion { $0.disablesAnimations = true } }
        }
    }

    private var gardenMenu: some View {
        Menu {
            Button { panel = .inventory } label: { Label("Kho đồ", systemImage: "shippingbox") }
                .accessibilityHint("Xem hạt giống và vật phẩm")
            if game == .farm {
                Button { panel = .orders } label: { Label("Đơn hàng NPC", systemImage: "list.clipboard") }
                    .accessibilityHint("Xem yêu cầu và giao đơn")
            }
            Button { panel = .friends } label: { Label("Ghé vườn bạn", systemImage: "person.2") }
                .accessibilityHint("Chọn bạn để ghé xem vườn")
            Button { panel = .leaderboard } label: { Label("Bảng xếp hạng", systemImage: "trophy") }
                .accessibilityHint("Xem điểm tuần của bạn và bạn bè")
        } label: {
            Label("Tiện ích vườn", systemImage: "ellipsis.circle")
        }
        .accessibilityLabel("Tiện ích vườn")
        .accessibilityHint("Mở kho đồ, đơn hàng hoặc các mục bạn bè")
    }

    private func summary(_ snapshot: GardenSnapshot) -> some View {
        HStack {
            Label("\(snapshot.quantity("gold")) vàng", systemImage: "sparkles")
                .foregroundStyle(KinnectTheme.amber)
            Spacer()
            if let xp = snapshot.xp {
                Label("\(xp) XP", systemImage: "star")
                    .foregroundStyle(KinnectTheme.accentBright)
                    .accessibilityLabel("\(xp) điểm kinh nghiệm")
            }
        }
        .font(.subheadline.weight(.semibold))
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(KinnectTheme.surface)
    }

    @ViewBuilder private var status: some View {
        if state.isSubmitting {
            ProgressView("Đang gửi thao tác")
                .padding(8)
        } else if let message = state.errorMessage {
            VStack(alignment: .leading, spacing: 6) {
                Text(message).foregroundStyle(KinnectTheme.danger)
                if state.canRetry {
                    Button("Gửi lại thao tác") { Task { await state.retry() } }
                        .disabled(state.isLoading)
                        .accessibilityHint("Gửi lại thao tác vừa thực hiện")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(KinnectTheme.surface)
        }
    }

    private func send(_ command: GardenCommand) {
        Task { await state.send(command) }
    }

    @ViewBuilder private func panelView(_ panel: Panel) -> some View {
        switch panel {
        case .friends:
            GardenSocialView(api: state.api, showsLeaderboard: false)
        case .leaderboard:
            GardenSocialView(api: state.api, showsLeaderboard: true)
        case .inventory:
            detailSheet("Kho đồ") { _ in
                if let snapshot = state.snapshot { inventory(snapshot) }
            }
        case .orders:
            detailSheet("Đơn hàng NPC") { _ in
                if let snapshot = state.snapshot { orders(snapshot.orders ?? []) }
            }
        case .slot(let id):
            detailSheet(game == .farm ? "Ô đất \(id)" : "Chậu \(id)") { viewport in
                if let snapshot = state.snapshot, let slot = snapshot.slots.first(where: { $0.id == id }) {
                    cropActions(slot, snapshot: snapshot, viewport: viewport)
                }
            }
        case .station(let id):
            detailSheet("Trạm sản xuất") { viewport in
                if let snapshot = state.snapshot, let station = snapshot.boardStations.first(where: { $0.id == id }) {
                    stationActions(station, snapshot: snapshot, viewport: viewport)
                }
            }
        }
    }

    private func detailSheet<Content: View>(_ title: String,
                                           @ViewBuilder content: @escaping (CGSize) -> Content) -> some View {
        NavigationStack {
            GeometryReader { viewport in
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        status
                        content(viewport.size)
                    }
                    .frame(maxWidth: 650)
                    .frame(maxWidth: .infinity)
                    .padding()
                }
                .coordinateSpace(name: panelSpace)
            }
            .background(KinnectTheme.background.ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Đóng") { panel = nil }
                        .accessibilityHint("Về khu vườn")
                }
            }
        }
    }

    @ViewBuilder private func inventory(_ snapshot: GardenSnapshot) -> some View {
        let items = (snapshot.inventory ?? []).filter { $0.quantity > 0 }
        if items.isEmpty { Text("Kho đồ đang trống.") }
        ForEach(items) { item in
            HStack {
                Text(item.name)
                Spacer()
                Text(item.quantity.formatted()).monospacedDigit()
            }
            .accessibilityElement(children: .combine)
            .kinnectCard()
        }
        if let seeds = snapshot.seedShop, !seeds.isEmpty {
            Text("Hạt giống").font(.headline).accessibilityAddTraits(.isHeader)
            ForEach(seeds) { seed in
                let name = seed.name ?? GardenItem.cropName(seed.cropId)
                actionButton("Mua hạt \(name) · \(seed.priceGold) vàng", icon: "leaf",
                             hint: "Thêm một hạt giống vào kho",
                             enabled: snapshot.quantity("gold") >= seed.priceGold,
                             command: GardenCommand(.buySeed, cropId: seed.cropId))
            }
        }
    }

    @ViewBuilder private func orders(_ orders: [GardenOrder]) -> some View {
        if orders.isEmpty { Text("Chưa có đơn hàng.") }
        ForEach(orders) { order in
            VStack(alignment: .leading, spacing: 8) {
                Text(order.name ?? "Đơn hàng").font(.headline).accessibilityAddTraits(.isHeader)
                ForEach(order.items) { item in
                    Text("\(item.quantity) × \(GardenItem.name(for: item.id))")
                }
                Text("Thưởng \(order.rewardGold) vàng và \(order.rewardXp ?? 0) XP")
                    .foregroundStyle(KinnectTheme.amber)
                if order.fulfilled {
                    Label("Đã giao", systemImage: "checkmark.circle").foregroundStyle(KinnectTheme.success)
                } else {
                    actionButton(order.canFulfill ? "Giao đơn" : "Chưa đủ nông sản", icon: "shippingbox",
                                 hint: "Giao \(order.name ?? "đơn hàng") để nhận thưởng", enabled: order.canFulfill,
                                 command: GardenCommand(.fulfillOrder, orderId: order.orderId))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .kinnectCard()
        }
    }

    @ViewBuilder private func cropActions(_ slot: GardenSlot, snapshot: GardenSnapshot, viewport: CGSize) -> some View {
        if game == .skyGarden { GardenPotDetails(pot: slot.pot) }
        if let job = slot.job {
            Text(GardenItem.cropName(job.cropId)).font(.headline).accessibilityAddTraits(.isHeader)
            GardenViewportTimer(job: job, clock: state.clock, enabled: scenePhase == .active,
                                viewport: viewport, space: panelSpace) { seconds in
                GardenJobStatus(job: job, seconds: seconds, isCrop: true)
                if job.wateredAtMs == nil {
                    actionButton("Tưới cây", icon: "drop", hint: "Tưới cây để có thể thu hoạch khi chín",
                                 command: GardenCommand(.water, slotId: slot.id, jobId: job.jobId))
                }
                if game == .skyGarden && job.hasBug == true && job.bugCaught != true {
                    actionButton("Bắt bọ", icon: "ladybug", hint: "Tăng số quả nhận được khi thu hoạch",
                                 command: GardenCommand(.catchBug, slotId: slot.id, jobId: job.jobId))
                }
                actionButton("Thu hoạch", icon: "basket", hint: "Đưa nông sản và hạt vào kho",
                             enabled: seconds == 0 && job.wateredAtMs != nil,
                             command: GardenCommand(.harvest, slotId: slot.id, jobId: job.jobId))
            }
        } else {
            let crops = snapshot.seedShop?.map(\.cropId) ?? [game.starterCrop]
            Text("Chọn hạt giống").font(.headline).accessibilityAddTraits(.isHeader)
            ForEach(crops, id: \.self) { cropId in
                let count = snapshot.quantity("seed:\(cropId)")
                actionButton("Trồng \(GardenItem.cropName(cropId)) · \(count) hạt", icon: "leaf",
                             hint: "Gieo một hạt vào ô này", enabled: count > 0,
                             command: GardenCommand(.plant, slotId: slot.id, cropId: cropId))
            }
            if let cost = slot.pot?.upgradeCostGold {
                actionButton("Nâng chậu · \(cost) vàng", icon: "arrow.up.circle",
                             hint: "Nâng phẩm chất chậu để đổi hiệu ứng",
                             enabled: slot.pot?.canUpgrade == true && snapshot.quantity("gold") >= cost,
                             command: GardenCommand(.upgradePot, slotId: slot.id))
            }
        }
    }

    private func stationActions(_ station: GardenBoardStation, snapshot: GardenSnapshot, viewport: CGSize) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Label(station.data.name, systemImage: station.icon).font(.headline).accessibilityAddTraits(.isHeader)
            ForEach(station.data.outputs) { item in
                Label("Nhận \(item.quantity) × \(item.name)", systemImage: "shippingbox")
            }
            if let job = station.data.job {
                GardenViewportTimer(job: job, clock: state.clock, enabled: scenePhase == .active,
                                    viewport: viewport, space: panelSpace) { seconds in
                    GardenJobStatus(job: job, seconds: seconds, isCrop: false)
                    actionButton(station.isAnimal ? "Thu trứng" : "Lấy sản phẩm", icon: "basket",
                                 hint: "Đưa sản phẩm vào kho", enabled: seconds == 0,
                                 command: GardenCommand(station.isAnimal ? .collectAnimal : .collectCraft,
                                                        slotId: station.id, jobId: job.jobId))
                }
            } else {
                ForEach(station.data.inputs) { item in
                    Text("Cần \(item.quantity) × \(item.name) · Có \(snapshot.quantity(item.id))")
                }
                actionButton(station.isAnimal ? "Cho gà ăn" : "Bắt đầu chế biến", icon: station.icon,
                             hint: "Dùng nguyên liệu trong kho để bắt đầu",
                             enabled: station.data.inputs.allSatisfy { snapshot.quantity($0.id) >= $0.quantity },
                             command: GardenCommand(station.isAnimal ? .feedAnimal : .startCraft, slotId: station.id))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .kinnectCard()
    }

    private func actionButton(_ title: String, icon: String, hint: String, enabled: Bool = true,
                              command: @autoclosure @escaping () -> GardenCommand) -> some View {
        Button { send(command()) } label: {
            Label(title, systemImage: icon)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        }
        .buttonStyle(.bordered)
        .disabled(!state.canAct || !enabled)
        .accessibilityLabel(title)
        .accessibilityHint(hint)
    }
}

private struct GardenBoard: View {
    let snapshot: GardenSnapshot
    let clock: GardenServerClock
    let timersEnabled: Bool
    var canAct = false
    var openSlot: ((Int) -> Void)?
    var openStation: ((Int) -> Void)?
    var send: ((GardenCommand) -> Void)?

    @Namespace private var viewportSpace
    @Environment(\.dynamicTypeSize) private var typeSize

    private var columns: [GridItem] {
        [GridItem(.adaptive(minimum: typeSize.isAccessibilitySize ? 250 : 148), spacing: 12, alignment: .top)]
    }

    var body: some View {
        GeometryReader { viewport in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 18) {
                    if snapshot.gameId == .skyGarden {
                        ForEach(cloudSections) { section in
                            cloudTier(section, viewport: viewport.size)
                        }
                    } else {
                        Text("Ô đất").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                        cropGrid(snapshot.slots, viewport: viewport.size)
                        if !snapshot.boardStations.isEmpty {
                            Text("Trạm sản xuất").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                            LazyVGrid(columns: columns, spacing: 12) {
                                ForEach(snapshot.boardStations) { station in
                                    tile(title: station.data.name, icon: station.icon, hint: "Xem nguyên liệu và sản phẩm",
                                         open: openStation.map { handler in { handler(station.id) } }) {
                                        jobStatus(station.data.job, isCrop: false, viewport: viewport.size)
                                    }
                                }
                            }
                        }
                    }
                }
                .frame(maxWidth: 820)
                .frame(maxWidth: .infinity)
                .padding(16)
            }
            .coordinateSpace(name: viewportSpace)
        }
    }

    private struct CloudSection: Identifiable {
        let id: Int
        let configuration: GardenTier?
        let slots: [GardenSlot]
    }

    private var cloudSections: [CloudSection] {
        let tiers = snapshot.tiers ?? []
        let slotsByTier = Dictionary(grouping: snapshot.slots) { slot in
            slot.tier ?? tiers.first(where: { $0.slotIds?.contains(slot.id) == true })?.tier ?? 1
        }
        let ids = Set(tiers.map(\.id)).union(slotsByTier.keys)
        return ids.sorted().map { id in
            CloudSection(id: id, configuration: tiers.first { $0.id == id }, slots: slotsByTier[id] ?? [])
        }
    }

    private func cloudTier(_ section: CloudSection, viewport: CGSize) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Label(section.configuration?.name ?? "Tầng mây \(section.id)", systemImage: "cloud.fill")
                .font(.title2.bold())
                .foregroundStyle(KinnectTheme.accentBright)
                .accessibilityAddTraits(.isHeader)
            if let tier = section.configuration, !tier.unlocked {
                if let send, let cost = tier.costGold {
                    Button { send(GardenCommand(.unlockTier, tier: tier.id)) } label: {
                        Label("Mở tầng · \(cost) vàng", systemImage: "lock.open")
                            .frame(minHeight: 44)
                    }
                    .buttonStyle(.bordered)
                    .disabled(!canAct || tier.canUnlock != true)
                    .accessibilityLabel("Mở tầng mây \(tier.id), \(cost) vàng")
                    .accessibilityHint("Thêm chậu trồng trên tầng này")
                } else {
                    Label("Đang khóa", systemImage: "lock")
                }
            } else {
                cropGrid(section.slots, viewport: viewport)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(KinnectTheme.accentSoft, in: RoundedRectangle(cornerRadius: KinnectTheme.radiusLG))
    }

    private func cropGrid(_ slots: [GardenSlot], viewport: CGSize) -> some View {
        LazyVGrid(columns: columns, spacing: 12) {
            ForEach(slots) { slot in
                let sky = snapshot.gameId == .skyGarden
                let title = sky ? "Chậu \(slot.id)" : "Ô đất \(slot.id)"
                tile(title: title, icon: sky ? "cloud.fill" : "leaf.fill", hint: "Xem chi tiết và chăm cây",
                     open: openSlot.map { handler in { handler(slot.id) } }) {
                    if let job = slot.job { Text(GardenItem.cropName(job.cropId)).fontWeight(.semibold) }
                    jobStatus(slot.job, isCrop: true, viewport: viewport)
                    if sky { GardenPotDetails(pot: slot.pot) }
                }
            }
        }
    }

    private func tile<Content: View>(title: String, icon: String, hint: String, open: (() -> Void)?,
                                     @ViewBuilder content: () -> Content) -> some View {
        let card = VStack(alignment: .leading, spacing: 8) {
            Label(title, systemImage: icon)
                .font(.headline)
                .foregroundStyle(KinnectTheme.accentBright)
            content().font(.subheadline)
        }
        .frame(maxWidth: .infinity, minHeight: 100, alignment: .topLeading)
        .kinnectCard()
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)

        return Group {
            if let open {
                Button(action: open) { card }
                    .buttonStyle(.plain)
                    .accessibilityHint(hint)
            } else {
                card
            }
        }
    }

    @ViewBuilder private func jobStatus(_ job: GardenJob?, isCrop: Bool, viewport: CGSize) -> some View {
        if let job {
            GardenViewportTimer(job: job, clock: clock, enabled: timersEnabled, viewport: viewport, space: viewportSpace) {
                GardenJobStatus(job: job, seconds: $0, isCrop: isCrop)
            }
        } else {
            Text(isCrop ? "Đang trống" : "Đang nghỉ").foregroundStyle(KinnectTheme.textSecondary)
        }
    }
}

private struct GardenBoardStation: Identifiable {
    let data: GardenStation
    let isAnimal: Bool

    var id: Int { data.slotId }
    var icon: String { isAnimal ? "bird" : "gearshape" }
}

private extension GardenSnapshot {
    var boardStations: [GardenBoardStation] {
        var result: [GardenBoardStation] = []
        if let animal = stations?.animal { result.append(GardenBoardStation(data: animal, isAnimal: true)) }
        if let craft = stations?.craft { result.append(GardenBoardStation(data: craft, isAnimal: false)) }
        return result
    }
}

private struct GardenPotDetails: View {
    let pot: GardenPot?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(pot?.qualityLabel ?? pot?.quality ?? "Đất nung")
                .font(.subheadline.weight(.semibold))
            Text(pot?.effectLabel ?? "Thời gian và sản lượng cơ bản")
                .font(.footnote)
        }
        .foregroundStyle(KinnectTheme.textSecondary)
        .accessibilityElement(children: .combine)
    }
}

private struct GardenJobStatus: View {
    let job: GardenJob
    let seconds: Int64?
    let isCrop: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            if let seconds, seconds > 0 {
                let minutes = seconds / 60
                let remainder = seconds % 60
                let time = String(format: "%02lld:%02lld", minutes, remainder)
                Label(time, systemImage: "clock")
                    .monospacedDigit()
                    .accessibilityLabel("Còn \(minutes) phút \(remainder) giây")
            } else if seconds == 0 {
                Label(isCrop && job.wateredAtMs == nil ? "Đã chín" : "Sẵn sàng thu", systemImage: "checkmark.circle")
                    .foregroundStyle(KinnectTheme.success)
            }
            if isCrop {
                Label(job.wateredAtMs == nil ? "Cần tưới" : "Đã tưới", systemImage: "drop")
                if job.bugCaught == true {
                    Label("Đã bắt bọ", systemImage: "checkmark.circle")
                } else if job.hasBug == true {
                    Label("Có bọ", systemImage: "ladybug").foregroundStyle(KinnectTheme.warning)
                }
            }
        }
        .foregroundStyle(KinnectTheme.textSecondary)
        .accessibilityElement(children: .combine)
    }
}

private struct GardenViewportTimer<Content: View>: View {
    private struct InViewport: PreferenceKey {
        static var defaultValue: Bool { false }
        static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
    }

    let job: GardenJob
    let clock: GardenServerClock
    let enabled: Bool
    let viewport: CGSize
    let space: Namespace.ID
    @ViewBuilder let content: (Int64?) -> Content
    @State private var isInViewport = false

    var body: some View {
        GardenJobTimer(job: job, clock: clock, enabled: enabled && isInViewport, content: content)
            .background {
                GeometryReader { geometry in
                    let frame = geometry.frame(in: .named(space))
                    Color.clear.preference(key: InViewport.self,
                                           value: CGRect(origin: .zero, size: viewport).intersects(frame))
                }
            }
            .onPreferenceChange(InViewport.self) { isInViewport = $0 }
            .onDisappear { isInViewport = false }
    }
}

private struct GardenJobTimer<Content: View>: View {
    private struct TimerID: Equatable {
        let jobId: String
        let readyAtMs: Int64
    }

    let job: GardenJob
    let clock: GardenServerClock
    let enabled: Bool
    @ViewBuilder let content: (Int64?) -> Content
    @State private var sample: (id: TimerID, seconds: Int64)?

    var body: some View {
        let id = TimerID(jobId: job.jobId, readyAtMs: job.readyAtMs)
        let current = secondsLeft()
        let seconds = current.map { now in
            guard enabled, let sample, sample.id == id else { return now }
            return min(sample.seconds, now)
        }
        content(seconds)
            .task(id: enabled ? id : nil) {
                guard enabled else { return }
                while !Task.isCancelled {
                    guard let seconds = secondsLeft() else { return }
                    sample = (id, seconds)
                    guard seconds > 0 else { return }
                    do {
                        try await Task.sleep(nanoseconds: 1_000_000_000)
                    } catch {
                        return
                    }
                }
            }
    }

    private func secondsLeft() -> Int64? {
        clock.remainingMs(until: job.readyAtMs).map { ($0 + 999) / 1_000 }
    }
}

@MainActor
private struct GardenSocialView: View {
    let api: GardenApiClient
    let showsLeaderboard: Bool

    @Environment(\.dismiss) private var dismiss
    @State private var friends: [GardenFriends.Friend] = []
    @State private var rankings: [GardenLeaderboard.Entry] = []
    @State private var selectedFriend: GardenFriends.Friend?
    @State private var isLoading = true
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            List {
                if isLoading {
                    ProgressView("Đang tải")
                } else if let errorMessage {
                    Text(errorMessage).foregroundStyle(KinnectTheme.danger)
                    Button("Tải lại") { Task { await load() } }
                        .accessibilityHint("Tải lại danh sách từ máy chủ")
                } else if showsLeaderboard {
                    Section {
                        if rankings.isEmpty { Text("Tuần này chưa có điểm.") }
                        ForEach(rankings) { entry in rankingRow(entry) }
                    } header: {
                        Text("Điểm tuần của bạn bè")
                    }
                } else {
                    if friends.isEmpty { Text("Chưa có bạn bè để ghé thăm.") }
                    ForEach(friends) { friend in
                        Button {
                            selectedFriend = friend
                        } label: {
                            HStack {
                                Label(friend.displayName, systemImage: "person.crop.circle")
                                Spacer()
                                Image(systemName: "chevron.right").accessibilityHidden(true)
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Vườn của \(friend.displayName)")
                        .accessibilityHint("Ghé thăm và xem cây đang trồng")
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(KinnectTheme.background.ignoresSafeArea())
            .navigationTitle(showsLeaderboard ? "Bảng xếp hạng" : "Ghé vườn bạn")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Đóng") { dismiss() }.accessibilityHint("Về khu vườn của bạn")
                }
            }
            .task { await load() }
            .refreshable { await load() }
            .sheet(item: $selectedFriend) { friend in
                GardenFriendView(api: api, friend: friend)
            }
        }
    }

    private func rankingRow(_ entry: GardenLeaderboard.Entry) -> some View {
        let isMe = entry.userId == AppState.shared.currentUser?.id
        let name = isMe ? "Bạn" : entry.name ?? friends.first(where: { $0.id == entry.userId })?.displayName ?? entry.userId
        return HStack(spacing: 12) {
            Text("\(entry.rank)")
                .monospacedDigit()
                .fontWeight(.semibold)
                .foregroundStyle(KinnectTheme.accentBright)
            Text(name).frame(maxWidth: .infinity, alignment: .leading)
            Text("\(entry.score) điểm").monospacedDigit()
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Hạng \(entry.rank), \(name), \(entry.score) điểm")
    }

    private func load() async {
        isLoading = true
        defer { isLoading = false }
        do {
            if showsLeaderboard {
                async let directory = try? api.friends()
                let leaderboard = try await api.leaderboard()
                let people = await directory ?? []
                guard !Task.isCancelled else { return }
                rankings = leaderboard.entries
                friends = people
            } else {
                let result = try await api.friends()
                guard !Task.isCancelled else { return }
                friends = result
            }
            errorMessage = nil
        } catch {
            if !Task.isCancelled { errorMessage = error.localizedDescription }
        }
    }
}

@MainActor
private struct GardenFriendView: View {
    let api: GardenApiClient
    let friend: GardenFriends.Friend

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var snapshot: GardenSnapshot?
    @State private var clock = GardenServerClock()
    @State private var isVisible = false
    @State private var isLoading = false
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let errorMessage, !isLoading {
                    VStack(spacing: 8) {
                        Text(errorMessage).foregroundStyle(KinnectTheme.danger)
                        Button("Tải lại") { Task { await load() } }
                            .accessibilityHint("Tải khu vườn của \(friend.displayName)")
                    }
                    .padding()
                }
                if let snapshot {
                    GardenBoard(snapshot: snapshot, clock: clock, timersEnabled: isVisible && scenePhase == .active)
                        .refreshable { await load() }
                } else if isLoading || errorMessage == nil {
                    Spacer()
                    ProgressView("Đang tải khu vườn")
                    Spacer()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(KinnectTheme.background.ignoresSafeArea())
            .navigationTitle("Vườn của \(friend.displayName)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Đóng") { dismiss() }.accessibilityHint("Về danh sách bạn bè")
                }
            }
            .onAppear { isVisible = true }
            .onDisappear { isVisible = false }
            .task { await load() }
            .onChange(of: scenePhase) { phase in
                if phase == .active { Task { await load() } }
            }
        }
    }

    private func load() async {
        guard !isLoading else { return }
        isLoading = true
        defer { isLoading = false }
        do {
            let result: GardenSnapshot
            if snapshot == nil {
                result = try await api.visit(friend.id)
            } else {
                result = try await api.friend(friend.id)
            }
            guard !Task.isCancelled else { return }
            clock.sync(serverNowMs: result.serverNowMs)
            snapshot = result
            errorMessage = nil
        } catch {
            if !Task.isCancelled {
                snapshot = nil
                errorMessage = error.localizedDescription
            }
        }
    }
}
