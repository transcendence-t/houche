import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(CommonCrypto) && canImport(CryptoKit)
import CommonCrypto
import CryptoKit
#endif

// Anonymous transport adapted from chelaile-mcp (MIT, see licenses/chelaile-mcp.txt).
struct ChelaileClient {
    private static let baseURL = "https://web.chelaile.net.cn/api/bus/"
    private static let userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781(0x6700143B) "
        + "NetType/WIFI MiniProgramEnv/Windows WindowsWechat/WMPF WindowsWechat(0x63090a13) "
        + "UnifiedPCWindowsWechat(0xf254160a) XWEB/18055"
    private static let defaults = [
        ("s", "h5"), ("wxs", "wx_app"), ("sign", "1"), ("h5RealData", "1"), ("v", "3.11.28"),
        ("src", "weixinapp_cx"), ("ctm_mp", "mp_wx"), ("vc", "2"), ("favoriteGray", "1"),
        ("gpstype", "wgs"), ("geo_type", "wgs"), ("scene", "1256")
    ]
    static let cities = TransitClient.assetLines("chelaile-cities", withExtension: "tsv").reduce(into: [String: String]()) { result, row in
        let parts = row.split(separator: "\t", maxSplits: 1)
        if parts.count == 2 { result[String(parts[0])] = String(parts[1]) }
    }
    let session: URLSession

    func routes(city: String, keyword: String) async throws -> [Route] {
        try await search(city: city, keyword: keyword).records("lines").compactMap(Self.route)
    }

    func searchStops(city: String, keyword: String) async throws -> [Stop] {
        Self.physicalStops(try await search(city: city, keyword: keyword).records("stations"), nearby: false)
    }

    private func search(city: String, keyword: String) async throws -> TransitRecord {
        let result = try await request("query!nSearch.action", city: city, fields: [
            ("key", TransitClient.searchKey(keyword)), ("supportPhyStn", "true")
        ])
        guard let search = result["result"] as? TransitRecord else { throw TransitFailure.invalidResponse }
        return search
    }

    func nearby(city: String, latitude: Double, longitude: Double) async throws -> [Stop] {
        let y = String(latitude)
        let x = String(longitude)
        let result = try await request("stop!encryptedHomePage.action", city: city, fields: [
            ("localCityId", "undefined"), ("lat", y), ("lng", x), ("geo_lat", y), ("geo_lng", x),
            ("type", "5"), ("permission", "0")
        ])
        return Self.physicalStops(result.records("nearSts"), nearby: true)
    }

    private static func physicalStops(_ rows: [TransitRecord], nearby: Bool) -> [Stop] {
        var groups: Set<String> = []
        return rows.compactMap { row in
            guard row.integer("subwayV2") != 1, row.integer("isSubway") != 1 else { return nil }
            let id = row.text("physicalStId")
            let name = row.text("sn")
            let distance = nearby ? row.integer("distance") : nil
            guard !id.isEmpty, !name.isEmpty, !nearby || (distance ?? -1) >= 0 else { return nil }
            let group = row.text("namesakeStId")
            guard groups.insert(group.isEmpty ? id : group).inserted else { return nil }
            return Stop(id: id, name: name, order: 0, meters: distance, source: .chelaile, groupID: group)
        }
    }

    func stopRoutes(city: String, stop: Stop) async throws -> [StopRoute] {
        let platforms = try await stationPlatforms(city: city, platform: stop.id, group: stop.groupID)
        var results: [String: StopRoute] = [:]
        var placeholders: [(String, String)] = []
        var loaded: Set<String> = [stop.id]
        for platform in platforms {
            let id = platform.text("physicalStId")
            let group = platform.text("namesakeStId")
            if !group.isEmpty && !stop.groupID.isEmpty && group != stop.groupID { continue }

            let lines = Self.stationLines(platform, stop: stop)
            if lines.isEmpty {
                if !id.isEmpty { placeholders.append((id, group.isEmpty ? stop.groupID : group)) }
            } else {
                loaded.insert(id)
                Self.merge(lines, into: &results)
            }
        }
        for (platform, group) in placeholders where loaded.insert(platform).inserted {
            let siblings = try await stationPlatforms(city: city, platform: platform, group: group)
            for sibling in siblings where sibling.text("physicalStId") == platform {
                Self.merge(Self.stationLines(sibling, stop: stop), into: &results)
            }
        }
        return results.values.sorted {
            if $0.route.name == $1.route.name { return $0.id < $1.id }
            return $0.route.name.localizedStandardCompare($1.route.name) == .orderedAscending
        }
    }

    private func stationPlatforms(city: String, platform: String, group: String) async throws -> [TransitRecord] {
        try await request("stop!encryptedPhyStnDetail.action", city: city, fields: [
            ("physicalStId", platform), ("namesakeStId", group), ("firstLineId", ""), ("stationId", ""),
            ("lat", ""), ("lng", ""), ("geo_lat", ""), ("geo_lng", ""), ("actionState", "1"), ("permission", "0")
        ]).records("stationList")
    }

    private static func stationLines(_ platform: TransitRecord, stop: Stop) -> [StopRoute] {
        platform.records("lines").compactMap { line in
            guard let rawRoute = line["line"] as? TransitRecord, let route = Self.route(rawRoute),
                  let target = line["targetStation"] as? TransitRecord,
                  let order = target.integer("order"), order > 0 else { return nil }
            let selected = Stop(id: target.text("sId"), name: stop.name, order: order,
                                latitude: target.decimal("wgsLat"), longitude: target.decimal("wgsLng"), source: .chelaile)
            let eta = line.records("stnStates").compactMap { $0.integer("travelTime") }.filter { $0 > 0 }.min()
            return StopRoute(route: route, stop: selected, preview: eta.map(etaText) ?? rawRoute.text("shortDesc"))
        }
    }

    private static func merge(_ lines: [StopRoute], into destination: inout [String: StopRoute]) {
        for line in lines where destination[line.id] == nil || !line.preview.isEmpty { destination[line.id] = line }
    }

    func stops(city: String, route: Route) async throws -> [Stop] {
        let response = try await request("line!encryptedLineDetail.action", city: city, fields: [
            ("lineId", route.id), ("lat", ""), ("lng", ""), ("geo_lat", ""), ("geo_lng", "")
        ])
        return response.records("stations").compactMap { row -> Stop? in
            let id = row.text("sId")
            let name = row.text("sn")
            guard let order = row.integer("order"), order > 0, !id.isEmpty, !name.isEmpty else { return nil }
            return Stop(id: id, name: name, order: order, latitude: row.decimal("wgsLat"),
                        longitude: row.decimal("wgsLng"), source: .chelaile)
        }
        .sorted { $0.order < $1.order }
    }

    func arrival(city: String, route: Route, stop: Stop) async throws -> Arrival {
        let order = String(stop.order)
        let valid = Self.validCoordinates(stop.latitude, stop.longitude)
        let lat = valid ? stop.latitude.map { String($0) } ?? "" : ""
        let lon = valid ? stop.longitude.map { String($0) } ?? "" : ""
        let response = try await request("line!encryptedBusDetail.action", city: city, fields: [
            ("cshow", "busDetail"), ("specail", "0"), ("specialType", "undefined"), ("lineId", route.id),
            ("targetOrder", order), ("specialTargetOrder", order), ("stationId", stop.id), ("lat", lat),
            ("lng", lon), ("geo_lat", lat), ("geo_lng", lon), ("userId", ""), ("h5Id", ""),
            ("unionId", ""), ("accountId", ""), ("secret", "")
        ])
        return Self.parseArrival(response, targetOrder: stop.order)
    }

    static func parseArrival(_ response: TransitRecord, targetOrder: Int) -> Arrival {
        if response.integer("realData") == 0 || response.text("realData") == "false" {
            return Arrival(headline: "未开通实时查询")
        }
        var vehicles: [Vehicle] = []
        var predictions: [(seconds: Int, stops: Int, distance: Int)] = []
        var nearestOrder = 0
        var arrivedAtTarget = false
        for bus in response.records("buses") {
            let order = bus.integer("order") ?? -1
            guard order > 0 || validCoordinates(bus.decimal("lat"), bus.decimal("lng")) else { continue }
            let id = bus.text("licence")
            let vehicleID = id == bus.text("busId") ? "" : id
            let arrived = bus.integer("state") == 1
            vehicles.append(Vehicle(id: vehicleID, stopName: "", order: order, arrived: arrived))
            if arrived && order == targetOrder {
                arrivedAtTarget = true
                continue
            }
            if order > targetOrder { continue }
            nearestOrder = max(nearestOrder, order)
            let estimate = bus.records("travels").first { $0.integer("order") == targetOrder }
            if let seconds = estimate?.integer("travelTime"), seconds > 0 {
                predictions.append((seconds, max(0, targetOrder - order), bus.integer("distanceToWaitStn") ?? -1))
            }
        }
        predictions.sort { $0.seconds < $1.seconds }
        if arrivedAtTarget {
            let next = predictions.first.map { "下一班 " + etaText($0.seconds) } ?? ""
            return Arrival(headline: "已到站", detail: next, seconds: 0, approaching: true, vehicles: vehicles)
        }
        if let best = predictions.first {
            let distance = best.distance > 0 ? "\(best.distance) 米" : ""
            var detail = TransitClient.combine(best.stops > 0 ? "还有 \(best.stops) 站" : "", distance)
            if predictions.count > 1 {
                detail = TransitClient.combine(detail, "下一班 " + etaText(predictions[1].seconds), separator: "\n")
            }
            return Arrival(headline: etaText(best.seconds), detail: detail, seconds: best.seconds,
                           approaching: (1...45).contains(best.seconds), vehicles: vehicles)
        }
        if nearestOrder > 0 {
            let away = targetOrder - nearestOrder
            return Arrival(headline: away == 0 ? "车辆接近本站" : "还有 \(away) 站",
                           detail: "暂无到站时间预测", vehicles: vehicles)
        }
        let plan = response.text("preStartTime")
        let status = (response["line"] as? TransitRecord)?.text("shortDesc") ?? ""
        let headline = status.isEmpty ? (vehicles.isEmpty ? "暂无实时车辆" : "车辆已过本站") : status
        return Arrival(headline: headline, detail: plan.isEmpty ? "" : "起点预计 \(plan) 发车", vehicles: vehicles)
    }

    private static func route(_ row: TransitRecord) -> Route? {
        guard row.integer("subwayV2") != 1, row.integer("isSubway") != 1 else { return nil }
        let id = row.text("lineId")
        var name = row.text("name")
        guard !id.isEmpty, !name.isEmpty else { return nil }
        if name.range(of: "^[A-Za-z]*[0-9]+$", options: .regularExpression) != nil { name += "路" }
        return Route(id: id, name: name, from: row.text("startSn"), to: row.text("endSn"),
                     direction: row.text("direction"), source: .chelaile)
    }

    private static func etaText(_ seconds: Int) -> String {
        (1...45).contains(seconds) ? "即将到站" : "\(max(1, Int((Double(seconds) / 60).rounded()))) 分钟"
    }

    private static func validCoordinates(_ lat: Double?, _ lon: Double?) -> Bool {
        guard let lat, let lon else { return false }
        return abs(lat) <= 90 && abs(lon) <= 180 && (lat != 0 || lon != 0)
    }

    func request(_ method: String, city: String, fields: [(String, String)]) async throws -> TransitRecord {
        #if canImport(CommonCrypto) && canImport(CryptoKit)
        let cityAlias = city.hasSuffix("市") ? String(city.dropLast()) : city
        guard let cityID = Self.cities[city] ?? Self.cities[cityAlias] else { throw TransitFailure.invalidResponse }
        var fieldsToSend = Self.defaults + [("cityId", cityID), ("localCityId", cityID)]
        for (name, value) in fields {
            if let index = fieldsToSend.firstIndex(where: { $0.0 == name }) { fieldsToSend[index].1 = value }
            else { fieldsToSend.append((name, value)) }
        }
        let signatureInput = fieldsToSend.map { "\"\($0.0)\"=\"\($0.1)\"" }.joined(separator: "&") + "qwihrnbtmj"
        let signature = Insecure.MD5.hash(data: Data(signatureInput.utf8))
            .map { String(format: "%02x", $0) }.joined()
        let query = TransitClient.form(fieldsToSend) + "&cryptoSign=" + signature
        guard let url = URL(string: Self.baseURL + method + "?" + query) else { throw TransitFailure.invalidResponse }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 9)
        request.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("https://servicewechat.com/wx71d589ea01ce3321/814/page-frame.html", forHTTPHeaderField: "Referer")
        request.setValue("1", forHTTPHeaderField: "xweb_xhr")
        request.setValue("text", forHTTPHeaderField: "Content-Type")
        request.setValue("cross-site", forHTTPHeaderField: "Sec-Fetch-Site")
        request.setValue("cors", forHTTPHeaderField: "Sec-Fetch-Mode")
        request.setValue("empty", forHTTPHeaderField: "Sec-Fetch-Dest")
        request.setValue("zh-CN,zh;q=0.9", forHTTPHeaderField: "Accept-Language")
        let body = try await TransitClient.responseData(for: request, session: session)
        guard let start = body.firstIndex(of: 0x7b), let end = body.lastIndex(of: 0x7d), start < end else {
            throw TransitFailure.invalidResponse
        }
        let response = try TransitClient.record(body.subdata(in: start..<(end + 1)))
        guard let envelope = response["jsonr"] as? TransitRecord, let data = envelope["data"] as? TransitRecord else {
            throw TransitFailure.invalidResponse
        }
        let encrypted = data.text("encryptResult")
        return encrypted.isEmpty ? data : try Self.decrypt(encrypted)
        #else
        throw TransitFailure.invalidResponse
        #endif
    }

    private static func decrypt(_ encrypted: String) throws -> TransitRecord {
        #if canImport(CommonCrypto) && canImport(CryptoKit)
        guard let cipher = Data(base64Encoded: encrypted, options: .ignoreUnknownCharacters) else {
            throw TransitFailure.invalidResponse
        }
        let key = Data("FF32AE65FBFD19414EAAFF6291A54B42".utf8)
        let capacity = cipher.count + kCCBlockSizeAES128
        var output = Data(count: capacity)
        var length = 0
        let status = output.withUnsafeMutableBytes { (outputBytes: UnsafeMutableRawBufferPointer) in
            cipher.withUnsafeBytes { (cipherBytes: UnsafeRawBufferPointer) in
                key.withUnsafeBytes { (keyBytes: UnsafeRawBufferPointer) in
                    CCCrypt(CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES),
                            CCOptions(kCCOptionPKCS7Padding | kCCOptionECBMode), keyBytes.baseAddress, key.count, nil,
                            cipherBytes.baseAddress, cipher.count, outputBytes.baseAddress, capacity, &length)
                }
            }
        }
        guard status == kCCSuccess else { throw TransitFailure.invalidResponse }
        return try TransitClient.record(Data(output.prefix(length)))
        #else
        throw TransitFailure.invalidResponse
        #endif
    }
}
