import SwiftUI

@main
struct HoucheApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var store = TransitStore()

    var body: some Scene {
        WindowGroup {
            NavigationStack { HomeView() }
                .environmentObject(store)
                .task(id: scenePhase) {
                    guard scenePhase == .active else { return }
                    repeat {
                        await store.refreshFavorites()
                        try? await Task.sleep(for: .seconds(30))
                    } while !Task.isCancelled
                }
                .task(id: ReminderPoll(active: scenePhase == .active, target: store.trackingID)) {
                    if scenePhase == .active { await store.pollReminder() }
                }
                .alert(item: $store.notice) { notice in
                    Alert(title: Text("到站提醒"), message: Text(notice.message), dismissButton: .default(Text("知道了")))
                }
        }
    }

    private struct ReminderPoll: Equatable {
        var active: Bool
        var target: String?
    }
}

struct BoardingStop: Codable, Hashable, Identifiable {
    let city: String
    let route: Route
    let stop: Stop

    var id: String { "\(city)\n\(route.id)\n\(stop.order)" }
}

struct Favorite: Codable, Identifiable {
    let target: BoardingStop
    var latest: Arrival?
    var checkedAt: Date?

    var id: String { target.id }
}

@MainActor
final class TransitStore: ObservableObject {
    private static let favoritesKey = "houche.favorites"
    private let defaults = UserDefaults.standard
    let client = TransitClient()

    @Published private(set) var favorites: [Favorite] = []
    @Published private(set) var trackingID: String?
    @Published var notice: ReminderNotice?
    private var tracking: (target: BoardingStop, expires: Date)?
    private var refreshing = false

    struct ReminderNotice: Identifiable {
        let id = UUID()
        let message: String
    }

    init() {
        if let data = defaults.data(forKey: Self.favoritesKey),
           let saved = try? JSONDecoder().decode([Favorite].self, from: data) {
            favorites = saved
        }
    }

    func favorite(for target: BoardingStop) -> Favorite? {
        favorites.first { $0.id == target.id }
    }

    func toggleFavorite(_ target: BoardingStop, latest: Arrival?, checkedAt: Date?) {
        if favorite(for: target) != nil {
            removeFavorite(id: target.id)
        } else {
            favorites.insert(Favorite(target: target, latest: latest, checkedAt: checkedAt), at: 0)
            save()
        }
    }

    func removeFavorite(id: String) {
        favorites.removeAll { $0.id == id }
        save()
    }

    func record(_ arrival: Arrival, for target: BoardingStop, at time: Date) {
        guard let index = favorites.firstIndex(where: { $0.id == target.id }) else { return }
        if let previous = favorites[index].checkedAt, previous > time { return }
        favorites[index].latest = arrival
        favorites[index].checkedAt = time
        save()
    }

    func refreshFavorites() async {
        guard !refreshing else { return }
        refreshing = true
        defer { refreshing = false }
        for favorite in favorites {
            if Task.isCancelled { return }
            let target = favorite.target
            let requestedAt = Date()
            if let arrival = try? await client.arrival(city: target.city, route: target.route, stop: target.stop),
               !Task.isCancelled {
                record(arrival, for: target, at: requestedAt)
            }
        }
    }

    func toggleReminder(_ target: BoardingStop) {
        if trackingID == target.id {
            tracking = nil
            trackingID = nil
        } else {
            tracking = (target, Date().addingTimeInterval(45 * 60))
            trackingID = target.id
        }
    }

    func pollReminder() async {
        guard let reminder = tracking else { return }
        while !Task.isCancelled, Date() < reminder.expires {
            let target = reminder.target
            if let arrival = try? await client.arrival(city: target.city, route: target.route, stop: target.stop),
               !Task.isCancelled, tracking?.expires == reminder.expires, Date() < reminder.expires,
               arrival.shouldNotify {
                notice = ReminderNotice(message: "\(target.route.name) · \(target.stop.name)\n\(arrival.headline)")
                break
            }
            try? await Task.sleep(for: .seconds(15))
        }
        if !Task.isCancelled, tracking?.expires == reminder.expires {
            tracking = nil
            trackingID = nil
        }
    }

    private func save() {
        if let data = try? JSONEncoder().encode(favorites) {
            defaults.set(data, forKey: Self.favoritesKey)
        }
    }
}

struct QueryMessage: View {
    let text: String
    var retry: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(text).foregroundStyle(.secondary)
            if let retry { Button("重试", action: retry) }
        }
    }
}
