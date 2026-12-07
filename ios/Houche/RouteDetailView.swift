import SwiftUI

struct RouteDetailView: View {
    let city: String
    let route: Route
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject private var store: TransitStore
    @State private var stops: [Stop] = []
    @State private var selected: Stop?
    @State private var loadingStops = true
    @State private var stopFailure = false
    @State private var arrival: Arrival?
    @State private var checkedAt: Date?
    @State private var arrivalFailure = false

    private struct ArrivalPoll: Equatable {
        let phase: ScenePhase
        let stop: Stop?
    }

    init(city: String, route: Route, boarding: Stop? = nil) {
        self.city = city
        self.route = route
        _selected = State(initialValue: boarding)
    }

    var body: some View {
        List {
            Section {
                Text(route.from.isEmpty ? route.heading : "\(route.from) → \(route.to)")
                    .font(.headline)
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
                if let arrival, !arrival.vehicles.isEmpty {
                    NavigationLink {
                        VehiclePositionsView(vehicles: arrival.vehicles, stops: stops)
                    } label: {
                        Label("车辆位置（\(arrival.vehicles.count)）", systemImage: "bus")
                    }
                }
                if let stop = selected {
                    let target = BoardingStop(city: city, route: route, stop: stop)
                    let favorite = store.favorite(for: target) != nil
                    Button {
                        store.toggleFavorite(target, latest: arrival, checkedAt: checkedAt)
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
                    if let count = arrival?.vehicles.filter({ $0.order == stop.order && !$0.arrived }).count,
                       count > 0, stop.order != stops.first?.order {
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
            Text(arrival.headline)
                .font(.title2.weight(.semibold))
                .foregroundStyle(Color.accentColor)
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
            Text("查询于 \(checkedAt.formatted(date: .omitted, time: .shortened))")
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
                if arrival?.vehicles.contains(where: { $0.order == stop.order && $0.arrived }) == true {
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
        loadCachedArrival(at: stop)
    }

    private func loadCachedArrival(at stop: Stop) {
        let saved = store.favorite(for: BoardingStop(city: city, route: route, stop: stop))
        if arrival == nil || (checkedAt ?? .distantPast) <= (saved?.checkedAt ?? .distantPast) {
            arrival = saved?.latest
            checkedAt = saved?.checkedAt
        }
        arrivalFailure = false
    }

    private func loadStops() async {
        do {
            let result = try await store.client.stops(city: city, route: route)
            guard !Task.isCancelled else { return }
            stops = result
            stopFailure = false
            if let stop = result.first(where: { $0.order == selected?.order }) ?? result.first {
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
        do {
            let current = try await store.client.arrival(city: city, route: route, stop: stop)
            guard !Task.isCancelled, selected == stop, (checkedAt ?? .distantPast) <= requestedAt else { return }
            arrival = current
            checkedAt = requestedAt
            arrivalFailure = false
            store.record(current, for: BoardingStop(city: city, route: route, stop: stop), at: requestedAt)
        } catch {
            if !Task.isCancelled, selected == stop, (checkedAt ?? .distantPast) <= requestedAt {
                arrivalFailure = true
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
                Text(route.name).font(.headline)
                Text(route.heading)
                if !route.from.isEmpty {
                    Text("发车站 · \(route.from)").foregroundStyle(.secondary)
                }
            }

            if failed {
                QueryMessage(text: "时刻表查询失败，请下拉重试。")
            } else if schedule == nil {
                ProgressView("正在查询发车时刻表…")
            }

            if let schedule {
                if let first = schedule.first {
                    LabeledContent("首班", value: first)
                }
                if let last = schedule.last {
                    LabeledContent("末班", value: last)
                }
                if let next = schedule.next {
                    LabeledContent("下一班预计发车", value: next)
                }
                if schedule.windows.count > 1 {
                    Section("运营时段") {
                        ForEach(Array(schedule.windows.enumerated()), id: \.offset) { item in
                            Text(item.element.label)
                        }
                    }
                }
                if !schedule.notice.isEmpty { QueryMessage(text: schedule.notice) }
                ForEach(Array(schedule.groups.enumerated()), id: \.offset) { item in
                    Section {
                        if let interval = item.element.interval { Text(interval).foregroundStyle(.secondary) }
                        ForEach(Array(item.element.rows.enumerated()), id: \.offset) { rowItem in
                            let row = rowItem.element
                            LabeledContent {
                                if let note = row.note { Text(note) }
                            } label: {
                                Text(row.time).monospacedDigit()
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
