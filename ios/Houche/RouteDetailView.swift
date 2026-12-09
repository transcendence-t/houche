import SwiftUI

struct RouteDetailView: View {
    let city: String
    private let boarding: Stop?
    @State private var route: Route
    @State private var previousStop: String?

    init(city: String, route: Route, boarding: Stop? = nil) {
        self.city = city
        self.boarding = boarding
        _route = State(initialValue: route)
    }

    var body: some View {
        RouteDirectionView(city: city, route: route, boarding: previousStop == nil ? boarding : nil,
                           previousStop: previousStop) { next, stop in
            previousStop = stop
            route = next
        }
        .id(route)
    }
}

private struct RouteDirectionView: View {
    let city: String
    let route: Route
    let previousStop: String?
    let reverseTo: (Route, String) -> Void
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject private var store: TransitStore
    @State private var stops: [Stop] = []
    @State private var selected: Stop?
    @State private var loadingStops = true
    @State private var stopFailure = false
    @State private var arrival: Arrival?
    @State private var checkedAt: Date?
    @State private var arrivalFailure = false
    @State private var arrivalIsLive = false
    @State private var lastAttemptAt: Date?
    @State private var findingReverse = false
    @State private var reverseMessage: String?
    @State private var reverseOptions: [Route] = []
    @State private var choosingReverse = false

    private var liveVehicles: [Vehicle] { arrivalIsLive ? arrival?.vehicles ?? [] : [] }

    private struct ArrivalPoll: Equatable {
        let phase: ScenePhase
        let stop: Stop?
    }

    init(city: String, route: Route, boarding: Stop?, previousStop: String?, reverseTo: @escaping (Route, String) -> Void) {
        self.city = city
        self.route = route
        self.previousStop = previousStop
        self.reverseTo = reverseTo
        _selected = State(initialValue: boarding)
    }

    var body: some View {
        List {
            Section {
                HStack {
                    Text(route.from.isEmpty ? route.heading : "\(route.from) → \(route.to)").font(.headline)
                    Spacer()
                    Button {
                        reverseMessage = nil
                        findingReverse = true
                    } label: {
                        Label(findingReverse ? "查询中…" : "换向", systemImage: "arrow.left.arrow.right")
                    }
                    .buttonStyle(.bordered)
                    .disabled(findingReverse)
                }
                if let reverseMessage {
                    Text(reverseMessage).font(.footnote).foregroundStyle(.secondary)
                }
                if let stop = selected {
                    arrivalSummary(stop)
                } else {
                    Text("请选择上车站").foregroundStyle(.secondary)
                }
            } header: { Text(city) }

            Section {
                NavigationLink {
                    TimetableView(city: city, route: route)
                } label: {
                    Label("发车时刻表", systemImage: "clock")
                }
                if !liveVehicles.isEmpty {
                    NavigationLink {
                        VehiclePositionsView(vehicles: liveVehicles, stops: stops)
                    } label: {
                        Label("车辆位置（\(liveVehicles.count)）", systemImage: "bus")
                    }
                }
                if let stop = selected {
                    let target = BoardingStop(city: city, route: route, stop: stop)
                    let favorite = store.favorite(for: target) != nil
                    Button {
                        store.toggleFavorite(target, latest: arrival, checkedAt: checkedAt, live: arrivalIsLive)
                    } label: {
                        Label(favorite ? "取消收藏" : "收藏本站", systemImage: favorite ? "star.fill" : "star")
                    }
                    let tracking = store.trackingID == target.id
                    Button {
                        store.toggleReminder(target)
                    } label: {
                        Label(tracking ? "取消到站提醒" : "开启前台到站提醒", systemImage: tracking ? "bell.slash" : "bell")
                    }
                }
            }

            Section("站序") {
                if loadingStops {
                    ProgressView("正在加载站点…")
                } else if stopFailure {
                    QueryMessage(text: "站点加载失败，请下拉重试。")
                } else if stops.isEmpty {
                    QueryMessage(text: "该方向暂无站点")
                }
                ForEach(stops, id: \.order) { stop in
                    let count = liveVehicles.filter { $0.order == stop.order && !$0.arrived }.count
                    if count > 0, stop.order != stops.first?.order {
                        Label("\(count) 辆车驶向\(stop.name)", systemImage: "bus")
                            .foregroundStyle(.green)
                            .font(.footnote)
                    }
                    stopRow(stop)
                }
            }
        }
        .navigationTitle(route.name)
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("选择反向线路", isPresented: $choosingReverse, titleVisibility: .visible) {
            ForEach(reverseOptions, id: \.self) { option in
                Button(option.from.isEmpty ? option.heading : "\(option.from) → \(option.to)") {
                    reverseTo(option, selected?.name ?? "")
                }
            }
        }
        .task(id: findingReverse) {
            if findingReverse { await findReverse() }
        }
        .task { await loadStops() }
        .task(id: ArrivalPoll(phase: scenePhase, stop: selected)) {
            if scenePhase == .active, let stop = selected {
                loadCachedArrival(at: stop)
                while !Task.isCancelled {
                    await loadArrival(at: stop)
                    try? await Task.sleep(for: .seconds(30))
                }
            }
        }
        .refreshable {
            if stops.isEmpty { await loadStops() }
            if let stop = selected { await loadArrival(at: stop) }
        }
    }

    @ViewBuilder
    private func arrivalSummary(_ stop: Stop) -> some View {
        Label("上车站 · \(stop.name)", systemImage: "mappin.circle")
            .font(.subheadline)
        if let arrival {
            PredictionLabel(headline: arrival.headline, checkedAt: checkedAt, live: arrivalIsLive)
                .font(.title2.weight(.semibold))
            if !arrival.detail.isEmpty {
                Text(arrival.detail).font(.subheadline).foregroundStyle(.secondary)
            }
        } else if !arrivalFailure {
            ProgressView("正在查询到站…")
        }
        if arrivalFailure {
            Text("到站查询失败，请下拉重试。").font(.footnote).foregroundStyle(.secondary)
        }
        if let checkedAt {
            Text("查询于 \(checkedAt.formatted(date: Calendar.current.isDateInToday(checkedAt) ? .omitted : .abbreviated, time: .shortened))")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func stopRow(_ stop: Stop) -> some View {
        Button {
            select(stop)
        } label: {
            HStack {
                Text("\(stop.order)").monospacedDigit().foregroundStyle(.secondary)
                Text(stop.name).foregroundStyle(.primary)
                Spacer()
                if liveVehicles.contains(where: { $0.order == stop.order && $0.arrived }) {
                    Text("已到站").font(.caption).foregroundStyle(.green)
                }
                if selected?.order == stop.order {
                    Image(systemName: "checkmark.circle.fill").accessibilityLabel("已选为上车站")
                }
            }
            .frame(minHeight: 32)
        }
    }

    private func select(_ stop: Stop) {
        guard stop != selected else { return }
        selected = stop
        arrival = nil
        checkedAt = nil
        lastAttemptAt = nil
        arrivalIsLive = false
        arrivalFailure = false
        loadCachedArrival(at: stop)
    }

    private func loadCachedArrival(at stop: Stop) {
        let saved = store.favorite(for: BoardingStop(city: city, route: route, stop: stop))
        if arrival == nil || (checkedAt ?? .distantPast) < (saved?.checkedAt ?? .distantPast) {
            arrival = saved?.latest
            checkedAt = saved?.checkedAt
            arrivalIsLive = false
        }
    }

    private func findReverse() async {
        do {
            let routes = try await store.client.routes(city: city, keyword: route.name)
            guard !Task.isCancelled else { return }
            reverseOptions = route.reverseDirections(in: routes)
            switch reverseOptions.count {
            case 0: reverseMessage = "未找到该线路的反向线路。"
            case 1: reverseTo(reverseOptions[0], selected?.name ?? "")
            default: choosingReverse = true
            }
        } catch {
            if !Task.isCancelled { reverseMessage = "换向查询失败，请重试。" }
        }
        findingReverse = false
    }

    private func loadStops() async {
        do {
            let result = try await store.client.stops(city: city, route: route)
            guard !Task.isCancelled else { return }
            stops = result
            stopFailure = false
            let stop = result.first { $0.order == selected?.order }
                ?? (previousStop == nil ? result.first : Stop.unique(named: previousStop, in: result))
            if let stop {
                select(stop)
            }
        } catch {
            guard !Task.isCancelled else { return }
            stopFailure = true
        }
        loadingStops = false
    }

    private func loadArrival(at stop: Stop) async {
        let requestedAt = Date()
        lastAttemptAt = requestedAt
        let target = BoardingStop(city: city, route: route, stop: stop)
        do {
            let current = try await store.client.arrival(city: city, route: route, stop: stop)
            guard !Task.isCancelled, selected == stop, lastAttemptAt == requestedAt else { return }
            arrival = current
            checkedAt = requestedAt
            arrivalFailure = false
            arrivalIsLive = true
            store.record(current, for: target, at: requestedAt)
        } catch {
            if !Task.isCancelled, selected == stop, lastAttemptAt == requestedAt {
                arrivalFailure = true
                arrivalIsLive = false
                store.recordFailure(for: target, at: requestedAt)
            }
        }
    }
}

private struct VehiclePositionsView: View {
    let vehicles: [Vehicle]
    let stops: [Stop]

    var body: some View {
        List(Array(vehicles.enumerated()), id: \.offset) { item in
            VStack(alignment: .leading, spacing: 5) {
                if !item.element.id.isEmpty { Text(item.element.id).font(.headline) }
                Text(position(item.element))
            }
            .padding(.vertical, 4)
        }
        .navigationTitle("车辆位置")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func position(_ vehicle: Vehicle) -> String {
        let target = stops.first { $0.order == vehicle.order }?.name ?? vehicle.stopName
        if target.isEmpty { return "位置未匹配到站点" }
        if vehicle.arrived { return "已到站 · \(target)" }
        if let previous = stops.first(where: { $0.order == vehicle.order - 1 }) {
            return "\(previous.name) → \(target)"
        }
        return "下一站 · \(target)"
    }
}

struct TimetableView: View {
    let city: String
    let route: Route
    @EnvironmentObject private var store: TransitStore
    @State private var schedule: DepartureSchedule?
    @State private var failed = false
    @State private var requestID = UUID()

    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Label(route.name, systemImage: "bus.fill").font(.title2.bold())
                    Text(route.heading).font(.headline)
                    if !route.from.isEmpty {
                        Text("发车站 · \(route.from)").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, 6)
                .listRowBackground(Color.blue.opacity(0.14))
            }

            if failed {
                QueryMessage(text: "时刻表查询失败，请下拉重试。")
            } else if schedule == nil {
                ProgressView("正在查询发车时刻表…")
            }

            if let schedule {
                if schedule.first != nil || schedule.last != nil {
                    HStack(spacing: 10) {
                        if let first = schedule.first { timeCard("首班", first, color: .blue) }
                        if let last = schedule.last { timeCard("末班", last, color: .blue) }
                    }
                    .listRowBackground(Color.clear)
                }
                if let next = schedule.next {
                    timeCard("下一班预计发车", next, color: .green)
                        .listRowBackground(Color.clear)
                }
                if schedule.windows.count > 1 {
                    Section("运营时段") {
                        ForEach(Array(schedule.windows.enumerated()), id: \.offset) { item in
                            Text(item.element.label).monospacedDigit()
                        }
                    }
                }
                let warning = schedule.kind == .historical || schedule.kind == .unavailable
                Label(schedule.notice, systemImage: warning ? "exclamationmark.circle" : "info.circle")
                    .font(.subheadline)
                    .listRowBackground((warning ? Color.orange : Color.blue).opacity(0.12))
                ForEach(Array(schedule.groups.enumerated()), id: \.offset) { item in
                    Section {
                        if let interval = item.element.interval {
                            Label(interval, systemImage: "clock").foregroundStyle(.secondary)
                        }
                        ForEach(Array(item.element.rows.enumerated()), id: \.offset) { rowItem in
                            let row = rowItem.element
                            let cancelled = row.note?.contains("停发") == true || row.note?.contains("取消") == true
                            HStack(spacing: 12) {
                                Text(row.time)
                                    .font(.body.weight(.semibold).monospacedDigit())
                                    .strikethrough(cancelled)
                                    .padding(.horizontal, 9)
                                    .padding(.vertical, 4)
                                    .background((cancelled ? Color.orange : Color.blue).opacity(0.14),
                                                in: RoundedRectangle(cornerRadius: 8))
                                if let note = row.note {
                                    Text(note).font(.subheadline).foregroundStyle(.secondary)
                                }
                            }
                        }
                    } header: {
                        if !item.element.title.isEmpty { Text(item.element.title) }
                    }
                }
            }
        }
        .navigationTitle("发车时刻表")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
    }

    private func timeCard(_ name: String, _ time: String, color: Color) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(name).font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
            Text(time).font(.title.bold().monospacedDigit())
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(color.opacity(0.14), in: RoundedRectangle(cornerRadius: 14))
    }

    private func load() async {
        let current = UUID()
        requestID = current
        failed = false
        do {
            let result = try await store.client.timetable(city: city, route: route)
            guard !Task.isCancelled, requestID == current else { return }
            schedule = result
        } catch {
            if !Task.isCancelled, requestID == current { failed = true }
        }
    }
}
