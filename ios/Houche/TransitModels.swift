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
