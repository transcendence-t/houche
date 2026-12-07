import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

typealias TransitRecord = [String: Any]

extension Dictionary where Key == String, Value == Any {
    func text(_ key: String) -> String {
        let value = self[key] as? String ?? (self[key] as? NSNumber)?.stringValue ?? ""
        return value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    func integer(_ key: String) -> Int? {
        (self[key] as? NSNumber)?.intValue ?? Int(text(key))
    }

    func decimal(_ key: String) -> Double? {
        guard let value = (self[key] as? NSNumber)?.doubleValue ?? Double(text(key)), value.isFinite else { return nil }
        return value
    }

    func records(_ key: String) -> [TransitRecord] {
        (self[key] as? [Any] ?? []).compactMap { $0 as? TransitRecord }
    }
}

struct TransitClient {
    private static let origin = "https://h5.mygolbs.com"
    private static let myGolbsCities = Set(assetLines("cities", withExtension: "txt"))
    private static let formCharacters = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._*")
    private let session: URLSession
    private var chelaile: ChelaileClient { ChelaileClient(session: session) }

    static let cities: [String] = {
        let additionalCities = ChelaileClient.cities.keys.filter {
            !myGolbsCities.contains($0) && !myGolbsCities.contains($0 + "市")
        }
        let names = myGolbsCities.union(additionalCities).subtracting(["南平市"])
        return ["南平市"] + names.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }()

    init(session: URLSession = .shared) {
        self.session = session
    }

    func routes(city: String, keyword: String) async throws -> [Route] {
        if usesChelaile(city) { return try await chelaile.routes(city: city, keyword: keyword) }

        let key = Self.searchKey(keyword)
        let local = city == "南平市" || city == "南平"
        let districtQuery = local ? key.replacingOccurrences(
            of: "^建阳区?\\s*(?=[A-Z0-9])", with: "", options: .regularExpression
        ) : key
        let districtOnly = districtQuery != key
        let variants = Self.myGolbsQueries(city: city, keyword: districtOnly ? districtQuery : keyword)
        var seen: Set<String> = []
        var result: [Route] = []
        for query in variants {
            let response = try await myGolbsRequest("119", city: city, fields: [("KEY", query)])
            for route in response.records("buslines").compactMap(Self.myGolbsRoute) {
                if districtOnly && !route.name.contains("建阳") && !route.name.contains("武夷新区") { continue }
                if seen.insert(route.id).inserted { result.append(route) }
            }
        }
        let target = districtQuery == "建阳区" ? "建阳" : districtQuery
        return result.sorted { Self.routeRank($0.name, target) < Self.routeRank($1.name, target) }
    }

    func searchStops(city: String, keyword: String) async throws -> [Stop] {
        if usesChelaile(city) { return try await chelaile.searchStops(city: city, keyword: keyword) }

        var seen: Set<String> = []
        var result: [Stop] = []
        for query in Self.myGolbsQueries(city: city, keyword: keyword) {
            let response = try await myGolbsRequest("110", city: city, fields: [("KEYWORD", query)])
            for row in response.records("busstations") {
                let name = row.text("stationName")
                let key = Self.searchKey(name)
                if key.isEmpty || !seen.insert(key).inserted { continue }
                let distance = row.integer("dist") ?? row.integer("distance") ?? -1
                result.append(Stop(id: key, name: name, order: 0, meters: distance >= 0 ? distance : nil))
            }
        }
        return result
    }

    func nearby(city: String, latitude: Double, longitude: Double) async throws -> [Stop] {
        if usesChelaile(city) { return try await chelaile.nearby(city: city, latitude: latitude, longitude: longitude) }

        let location = Self.wgsToGcj(latitude: latitude, longitude: longitude)
        let response = try await myGolbsRequest("106", city: city, fields: [
            ("LAT", String(location.0)), ("LNG", String(location.1))
        ])
        var seen: Set<String> = []
        return response.records("data").compactMap { row in
            let name = row.text("name")
            let key = Self.searchKey(name)
            guard !key.isEmpty, seen.insert(key).inserted else { return nil }
            let distance = row.integer("dis") ?? -1
            return Stop(id: key, name: name, order: 0, meters: distance >= 0 ? distance : nil)
        }
    }

    func stopRoutes(city: String, stop: Stop) async throws -> [StopRoute] {
        if stop.source == .chelaile { return try await chelaile.stopRoutes(city: city, stop: stop) }

        let response = try await myGolbsRequest("115", city: city, fields: [
            ("STATIONNAME", stop.name), ("ALL", "1")
        ])
        var seen: Set<String> = []
        return response.records("data").compactMap { row in
            guard let route = Self.myGolbsRoute(row), let order = row.integer("stationOrder"), order > 0 else { return nil }
            let selected = Stop(id: String(order), name: stop.name, order: order)
            let result = StopRoute(route: route, stop: selected, preview: Self.myGolbsStationPreview(row))
            return seen.insert(result.id).inserted ? result : nil
        }
        .sorted { $0.route.name.localizedStandardCompare($1.route.name) == .orderedAscending }
    }

    func stops(city: String, route: Route) async throws -> [Stop] {
        if route.source == .chelaile { return try await chelaile.stops(city: city, route: route) }

        let response = try await myGolbsRequest("103", city: city, fields: [
            ("LINENAME", route.name), ("DIRECTION", route.direction)
        ])
        return response.records("data").compactMap { row -> Stop? in
            let stationName = row.text("stationName")
            let name = stationName.isEmpty ? row.text("showName") : stationName
            guard !name.isEmpty, let order = row.integer("stationOrder"), order > 0 else { return nil }
            return Stop(id: String(order), name: name, order: order)
        }
        .sorted { $0.order < $1.order }
    }

    func arrival(city: String, route: Route, stop: Stop) async throws -> Arrival {
        if route.source == .chelaile { return try await chelaile.arrival(city: city, route: route, stop: stop) }

        let response = try await myGolbsRequest("104", city: city, fields: [
            ("LINENAME", route.name), ("DIRECTION", route.direction), ("STATIONORDER", String(stop.order))
        ])
        return Self.myGolbsArrival(response, stopOrder: stop.order)
    }

    func myGolbsRequest(_ command: String, city: String, fields: [(String, String)]) async throws -> TransitRecord {
        let requestCity = city == "南平" ? "南平市" : city
        let params = [("CMD", command), ("CITYNAME", requestCity), ("CITYKEY", "")] + fields
        var request = URLRequest(url: URL(string: Self.origin + "/ApiData.do")!,
                                 cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 9)
        request.httpMethod = "POST"
        request.httpBody = Data(Self.form(params).utf8)
        request.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue(Self.origin, forHTTPHeaderField: "Origin")
        request.setValue(Self.origin + "/", forHTTPHeaderField: "Referer")
        request.setValue("Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36", forHTTPHeaderField: "User-Agent")
        let payload = try await Self.responseData(for: request, session: session)
        let json = try Self.record(payload)
        guard json.integer("status") == 1 else { throw TransitFailure.invalidResponse }
        return json
    }

    func chelaileRequest(_ method: String, city: String, fields: [(String, String)]) async throws -> TransitRecord {
        try await chelaile.request(method, city: city, fields: fields)
    }

    private func usesChelaile(_ city: String) -> Bool {
        city != "南平" && !Self.myGolbsCities.contains(city) && ChelaileClient.cities[city] != nil
    }

    static func myGolbsArrival(_ response: TransitRecord, stopOrder: Int) -> Arrival {
        if response.integer("runState") == 1 { return Arrival(headline: "线路已停运") }
        if response.integer("hasReal") == 0 { return Arrival(headline: "未开通实时查询") }

        let stoppedOrders = Set(response.records("data").compactMap { row -> Int? in
            guard let index = row.integer("index"), index >= 0, (row.integer("arrive") ?? 0) > 0 else { return nil }
            return index + 1
        })
        let vehicles = response.records("list").compactMap { row -> Vehicle? in
            guard let index = row.integer("index"), index >= 0 else { return nil }
            let order = index + 1
            let status = row.text("statusType")
            return Vehicle(id: row.text("busNumber"), stopName: row.text("stationName"), order: order,
                           arrived: status.isEmpty ? stoppedOrders.contains(order) : status == "0")
        }
        let arrived = stoppedOrders.contains(stopOrder)
        var waiting = false
        var estimates: [Arrival] = []
        for row in response.records("routeOnStationRTimeInfoList") {
            let tip = row.text("busToStationTips")
            if tip.contains("等待发车") || tip.contains("未发车") {
                waiting = true
                continue
            }
            let stops = row.integer("busToStationCount") ?? 0
            if stops < 0 { continue }
            if let estimate = myGolbsEstimate(row, tip: tip, stops: stops) {
                estimates.append(estimate)
                if estimates.count == 2 { break }
            }
        }
        if var first = estimates.first {
            if estimates.count == 2 {
                let next = estimates[1]
                first.detail = combine(first.detail, "下一班 " + combine(next.headline, next.detail), separator: "\n")
            }
            if arrived { first.headline = "已到站" }
            first.approaching = arrived || first.approaching
            first.vehicles = vehicles
            return first
        }
        if arrived { return Arrival(headline: "已到站", seconds: 0, approaching: true, vehicles: vehicles) }
        let plan = response.text("planTime")
        let departure = plan.isEmpty ? "" : "起点预计 \(plan) 发车"
        return Arrival(headline: waiting ? "等待发车" : "暂无实时车辆", detail: departure, vehicles: vehicles)
    }

    private static func myGolbsEstimate(_ row: TransitRecord, tip: String, stops: Int) -> Arrival? {
        if tip.contains("已到站") || tip.contains("已进站") {
            return Arrival(headline: "已到站", seconds: 0, approaching: true)
        }
        if tip.contains("即将到站") || tip.contains("进站中") {
            return Arrival(headline: tip, approaching: true)
        }
        var time = row.text("busToStationTimeTips")
        let minutes = row.decimal("busToStationTime")
        if time.isEmpty, let minutes, minutes > 0 { time = "\(Int(ceil(minutes)))分钟" }

        var distance = row.text("busToStationDistanceTips")
        if distance.isEmpty, let meters = row.integer("busToStationDistance"), meters > 0 {
            distance = "\(meters)米"
        }
        if distance == "0米" { distance = "" }
        let stopText = tip.isEmpty && stops > 0 ? "\(stops)站" : tip
        if !time.isEmpty {
            var seconds = minutes.flatMap { $0 > 0 ? Int(ceil($0 * 60)) : nil }
            if time == "小于1分钟" { seconds = 45 }
            else if time.range(of: "^[0-9]{1,3}\\s*分钟$", options: .regularExpression) != nil {
                seconds = Int(time.prefix { $0.isNumber }).map { $0 * 60 }
            }
            return Arrival(headline: time, detail: combine(stopText, distance), seconds: seconds,
                           approaching: seconds.map { (1...45).contains($0) } == true)
        }
        if !stopText.isEmpty { return Arrival(headline: stopText, detail: distance) }
        return distance.isEmpty ? nil : Arrival(headline: distance)
    }

    private static func myGolbsStationPreview(_ row: TransitRecord) -> String {
        let status = row.text("neartext")
        let distance = row.text("neardis")
        if let separator = distance.firstIndex(of: "/"), distance[..<separator].contains("分钟") {
            let time = distance[..<separator].trimmingCharacters(in: .whitespacesAndNewlines)
            let meters = distance[distance.index(after: separator)...].trimmingCharacters(in: .whitespacesAndNewlines)
            if status.contains("到站") { return combine(status, combine(time, meters), separator: "\n") }
            return combine(time, combine(status, meters), separator: "\n")
        }
        let preview = combine(status, distance)
        return preview.isEmpty ? row.text("neartime") : preview
    }

    private static func myGolbsRoute(_ row: TransitRecord) -> Route? {
        let name = row.text("lineName")
        let direction = row.text("upperOrDown")
        guard !name.isEmpty, !direction.isEmpty else { return nil }
        return Route(id: "\(name):\(direction)", name: name, from: row.text("from"), to: row.text("to"), direction: direction)
    }

    private static func myGolbsQueries(city: String, keyword: String) -> [String] {
        var key = searchKey(keyword)
        if city.hasPrefix("南平") && key == "建阳区" { key = "建阳" }
        let original = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        var seen: Set<String> = []
        return [key, key.lowercased(), original]
            .filter { !$0.isEmpty && !(city.hasPrefix("南平") && $0 == "建阳区") && seen.insert($0).inserted }
    }

    private static func routeRank(_ name: String, _ query: String) -> Int {
        let key = searchKey(name)
        if key == query || key == query + "路" { return 0 }
        return key.hasPrefix(query) ? 1 : 2
    }

    static func searchKey(_ value: String) -> String {
        value.precomposedStringWithCompatibilityMapping
            .trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
    }

    static func assetLines(_ name: String, withExtension suffix: String) -> [String] {
        guard let url = Bundle.main.url(forResource: name, withExtension: suffix),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return text.split(whereSeparator: { $0.isNewline }).map(String.init)
    }

    static func combine(_ first: String, _ second: String, separator: String = " · ") -> String {
        if first.isEmpty { return second }
        return second.isEmpty ? first : first + separator + second
    }

    static func form(_ fields: [(String, String)]) -> String {
        fields.map { formEscape($0.0) + "=" + formEscape($0.1) }.joined(separator: "&")
    }

    private static func formEscape(_ value: String) -> String {
        value.addingPercentEncoding(withAllowedCharacters: formCharacters)?
            .replacingOccurrences(of: "%20", with: "+") ?? ""
    }

    static func responseData(for request: URLRequest, session: URLSession) async throws -> Data {
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else { throw TransitFailure.invalidResponse }
        return data
    }

    static func record(_ data: Data) throws -> TransitRecord {
        guard let result = try JSONSerialization.jsonObject(with: data) as? TransitRecord else {
            throw TransitFailure.invalidResponse
        }
        return result
    }

    // Adapted from Trackr CoordTransform.kt (MIT, see licenses/Trackr.txt).
    static func wgsToGcj(latitude lat: Double, longitude lon: Double) -> (Double, Double) {
        if !(72.004...137.8347).contains(lon) || !(0.8293...55.8271).contains(lat) { return (lat, lon) }
        let x = lon - 105
        let y = lat - 35
        let xPi = x * Double.pi
        let yPi = y * Double.pi
        let wave = (20 * sin(6 * xPi) + 20 * sin(2 * xPi)) * 2 / 3
        var dLat = -100.0 + 2 * x + 3 * y
        dLat += 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        dLat += wave + (20 * sin(yPi) + 40 * sin(yPi / 3)) * 2 / 3
        dLat += (160 * sin(yPi / 12) + 320 * sin(yPi / 30)) * 2 / 3
        var dLon = 300 + x + 2 * y
        dLon += 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        dLon += wave + (20 * sin(xPi) + 40 * sin(xPi / 3)) * 2 / 3
        dLon += (150 * sin(xPi / 12) + 300 * sin(xPi / 30)) * 2 / 3
        let earth = 6_378_245.0
        let eccentricity = 0.00669342162296594323
        let radians = lat * .pi / 180
        let magic = 1 - eccentricity * sin(radians) * sin(radians)
        let root = sqrt(magic)
        let latDelta = dLat * magic * root / (earth * (1 - eccentricity)) * 180 / .pi
        let lonDelta = dLon * root / (earth * cos(radians)) * 180 / .pi
        return (lat + latDelta, lon + lonDelta)
    }
}
