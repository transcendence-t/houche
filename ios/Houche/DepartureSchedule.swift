import Foundation

struct DepartureSchedule {
    enum Kind: Equatable {
        case planned, predicted, historical, interval, unpublished, unavailable
    }

    struct Window {
        var first: String?
        var last: String?

        var label: String {
            [first.map { "首班 \($0)" }, last.map { "末班 \($0)" }]
                .compactMap { $0 }.joined(separator: " · ")
        }
    }

    struct Group {
        var title: String
        var rows: [Row]
        var interval: String? = nil

        // Keep notes in sequence, with a separate grid for each run of plain times.
        var displayRows: [[Row]] {
            var result: [[Row]] = []
            for row in rows {
                if row.note == nil, let last = result.last?.first, last.note == nil {
                    result[result.count - 1].append(row)
                } else {
                    result.append([row])
                }
            }
            return result
        }
    }

    struct Row {
        var time: String
        var note: String? = nil
    }

    var windows: [Window] = []
    var next: String?
    var kind: Kind = .unpublished
    var groups: [Group] = []

    var first: String? { windows.count == 1 ? windows.first?.first : nil }
    var last: String? { windows.count == 1 ? windows.first?.last : nil }

    var notice: String {
        switch kind {
        case .planned: return "起点站计划发车时间"
        case .predicted: return "起点站发车预测，仅供参考"
        case .historical: return "以下为历史发车时间，仅供参考"
        case .interval: return groups.isEmpty ? "按间隔发车，暂无逐班时刻" : "以下为发车间隔"
        case .unpublished: return "暂无逐班发车时刻"
        case .unavailable: return "逐班时刻查询失败，可以下拉重试。"
        }
    }

    static func myGolbs(city: String, detail: TransitRecord, departures: TransitRecord?) -> Self {
        var windows = detail.records("firstLast").compactMap { window($0.text("first"), $0.text("last")) }
        if windows.isEmpty, let fallback = window(detail.text("beginTime"), detail.text("endTime")) {
            windows = [fallback]
        }
        var result = Self(windows: windows, next: time(detail.text("planTime")))
        guard let departures else { return result }
        result.next = time(departures.text("nextTime")) ?? result.next
        result.groups = departures.records("list").compactMap { group in
            let rows = group.records("times").compactMap { item -> Row? in
                guard let departure = time(item.text("time")) else { return nil }
                let note = item.text("noteText")
                if item.integer("isDelete") == 1, !note.contains("停发"), !note.contains("取消") {
                    return Row(time: departure, note: note.isEmpty ? "停发" : "停发 · \(note)")
                }
                return Row(time: departure, note: note.isEmpty ? nil : note)
            }
            return rows.isEmpty ? nil : Group(title: group.text("group"), rows: rows)
        }
        if !result.groups.isEmpty {
            result.kind = departures.integer("special") == 1 && city != "泉州市" ? .planned : .predicted
        }
        return result
    }

    static func chelaile(detail: TransitRecord, departures: TransitRecord?) -> Self {
        let line = detail["line"] as? TransitRecord ?? [:]
        let hours = window(line.text("firstTime"), line.text("lastTime"))
        var result = Self(windows: hours.map { [$0] } ?? [], next: time(detail.text("preStartTime")))
        guard let departures else { return result }
        let intervalService = departures.integer("timeTableType") == 2
        let block = departures["timetable"] as? TransitRecord ?? [:]
        let title = block.text("depTitle")
        let historical = title.contains("历史") || (title.isEmpty && intervalService)
        if !historical { result.next = time(block.text("nearDepTime")) ?? result.next }
        result.groups = block.records("timetable").compactMap { group in
            var times = group.records("schedules").compactMap { time($0.text("time")) }
            if times.isEmpty {
                times = (group["times"] as? [String] ?? []).compactMap { time($0) }
            }
            let headway = group.integer("depInterval") ?? 0
            guard !times.isEmpty || headway > 0 else { return nil }
            let limits = [time(group.text("fTime")), time(group.text("eTime"))].compactMap { $0 }
            return Group(title: limits.joined(separator: " – "), rows: times.map { Row(time: $0) },
                         interval: headway > 0 ? "约 \(headway) 分钟一班" : nil)
        }
        if result.groups.contains(where: { !$0.rows.isEmpty }) {
            result.kind = historical ? .historical : .predicted
        } else if intervalService || !result.groups.isEmpty {
            result.kind = .interval
        }
        return result
    }

    private static func window(_ first: String, _ last: String) -> Window? {
        let first = time(first)
        let last = time(last)
        return first == nil && last == nil ? nil : Window(first: first, last: last)
    }

    private static func time(_ value: String) -> String? {
        let text = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.range(of: #"^[0-9]{1,2}:[0-5][0-9]$"#, options: .regularExpression) == nil ? nil : text
    }
}

extension TransitClient {
    func timetable(city: String, route: Route) async throws -> DepartureSchedule {
        switch route.source {
        case .myGolbs:
            let detail = try await myGolbsRequest("103", city: city, fields: [
                ("LINENAME", route.name), ("DIRECTION", route.direction)
            ])
            let hours = DepartureSchedule.myGolbs(city: city, detail: detail, departures: nil)
            let id = detail.text("routeId")
            guard detail.integer("showDepart") == 1, !id.isEmpty else { return hours }
            do {
                let departures = try await myGolbsRequest("207", city: city, fields: [
                    ("DIRECTION", route.direction), ("ROUTEID", id)
                ])
                return DepartureSchedule.myGolbs(city: city, detail: detail, departures: departures)
            } catch {
                return try fallback(hours, error: error)
            }
        case .chelaile:
            let detail = try await chelaileRequest("line!encryptedLineDetail.action", city: city, fields: [
                ("lineId", route.id), ("lat", ""), ("lng", ""), ("geo_lat", ""), ("geo_lng", "")
            ])
            let line = detail["line"] as? TransitRecord ?? [:]
            let name = line.text("name")
            let lineNo = name.isEmpty
                ? route.name.replacingOccurrences(of: #"^([A-Z]*[0-9]+)路$"#, with: "$1", options: [.regularExpression, .caseInsensitive])
                : name
            do {
                let departures = try await chelaileRequest("line!preStartTimetableNew.action", city: city, fields: [
                    ("lineId", route.id), ("lineNo", lineNo), ("direction", route.direction)
                ])
                return DepartureSchedule.chelaile(detail: detail, departures: departures)
            } catch {
                let hours = DepartureSchedule.chelaile(detail: detail, departures: nil)
                return try fallback(hours, error: error)
            }
        }
    }

    private func fallback(_ hours: DepartureSchedule, error: any Error) throws -> DepartureSchedule {
        try Task.checkCancellation()
        guard !hours.windows.isEmpty || hours.next != nil else { throw error }
        var schedule = hours
        schedule.kind = .unavailable
        return schedule
    }
}
