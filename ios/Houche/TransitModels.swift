import Foundation

enum TransitProvider: String, Codable, Hashable {
    case myGolbs
    case chelaile
}

struct Route: Codable, Hashable, Identifiable {
    var id: String
    var name: String
    var from: String
    var to: String
    var direction: String
    var source: TransitProvider = .myGolbs

    var heading: String { to.isEmpty ? "方向 \(direction)" : "开往 \(to)" }

    func reverseDirections(in routes: [Route]) -> [Route] {
        let nameKey = TransitClient.searchKey(name)
        var seen: Set<String> = []
        func endpointsSwapped(_ other: Route) -> Bool {
            !from.isEmpty && !to.isEmpty && from != to && other.from == to && other.to == from
        }
        let matches = routes.filter { other in
            guard other.source == source, TransitClient.searchKey(other.name) == nameKey,
                  other.id != id || other.direction != direction,
                  seen.insert("\(other.id)\n\(other.direction)").inserted else { return false }
            return endpointsSwapped(other)
                || (!direction.isEmpty && !other.direction.isEmpty && direction != other.direction)
        }
        let swapped = matches.filter(endpointsSwapped)
        return swapped.isEmpty ? matches : swapped
    }
}

struct Stop: Codable, Hashable, Identifiable {
    var id: String
    var name: String
    var order: Int
    var meters: Int? = nil
    var latitude: Double? = nil
    var longitude: Double? = nil
    var source: TransitProvider = .myGolbs
    var groupID: String = ""

    static func unique(named name: String?, in stops: [Stop]) -> Stop? {
        guard let name, !name.isEmpty else { return nil }
        let matches = stops.filter { TransitClient.searchKey($0.name) == TransitClient.searchKey(name) }
        return matches.count == 1 ? matches[0] : nil
    }
}

enum PredictionFreshness {
    static func isOld(checkedAt: Date?, live: Bool, now: Date) -> Bool {
        guard live, let checkedAt else { return true }
        let age = now.timeIntervalSince(checkedAt)
        return age < 0 || age >= 120
    }
}

struct StopRoute: Identifiable {
    var route: Route
    var stop: Stop
    var preview: String

    var id: String { "\(route.id):\(stop.order)" }
}

struct Vehicle: Codable, Hashable {
    var id: String
    var stopName: String
    var order: Int
    var arrived: Bool
}

struct Arrival: Codable {
    var headline: String
    var detail: String = ""
    var seconds: Int? = nil
    var approaching: Bool = false
    var vehicles: [Vehicle] = []

    var shouldNotify: Bool {
        approaching || seconds.map { (1...120).contains($0) } == true
    }
}

enum TransitFailure: LocalizedError {
    case invalidResponse

    var errorDescription: String? { "暂时无法查询公交信息，请稍后再试。" }
}
