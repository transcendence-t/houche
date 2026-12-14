import CoreLocation
import SwiftUI

struct HomeView: View {
    @AppStorage("houche.city") private var city = "南平市"
    @EnvironmentObject private var store: TransitStore

    var body: some View {
        List {
            Section {
                NavigationLink {
                    SearchView(city: city)
                } label: {
                    Label("搜索线路或公交站", systemImage: "magnifyingglass")
                        .font(.headline)
                        .padding(.vertical, 4)
                }
                NavigationLink {
                    NearbyView(city: city)
                } label: {
                    Label("附近站点", systemImage: "location")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
            Section("我的收藏") {
                if store.favorites.isEmpty {
                    Text("在线路详情选择上车站后，可以收藏本站。")
                        .foregroundStyle(.secondary)
                }
                ForEach(store.favorites) { favorite in
                    let target = favorite.target
                    NavigationLink {
                        RouteDetailView(city: target.city, route: target.route, boarding: target.stop)
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(target.route.name).font(.headline)
                                Text(target.stop.name).font(.subheadline.weight(.medium))
                                Spacer(minLength: 4)
                                if let latest = favorite.latest {
                                    PredictionLabel(headline: latest.headline, checkedAt: favorite.checkedAt,
                                                    live: store.isLive(favorite))
                                        .font(.title3.bold().monospacedDigit())
                                        .layoutPriority(1)
                                } else {
                                    Text("等待查询").font(.subheadline)
                                }
                            }
                            favoriteInfo(target.route.heading, detail: favorite.latest?.detail ?? "")
                            if let checked = favorite.checkedAt {
                                Text("\(target.city) · 更新于 \(checked.formatted(date: Calendar.current.isDateInToday(checked) ? .omitted : .abbreviated, time: .shortened))")
                                    .font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                        .padding(.vertical, 2)
                    }
                    .swipeActions {
                        Button("取消收藏", role: .destructive) {
                            store.removeFavorite(id: target.id)
                        }
                    }
                }
            }
        }
        .navigationTitle("候车")
        .refreshable { await store.refreshFavorites() }
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                NavigationLink(city) { CityPicker(city: $city) }
                    .accessibilityLabel("选择城市，当前\(city)")
            }
        }
    }

    private func favoriteInfo(_ direction: String, detail: String) -> some View {
        let lines = detail.split(separator: "\n", maxSplits: 1)
        return VStack(alignment: .leading, spacing: 3) {
            ViewThatFits(in: .horizontal) {
                HStack {
                    Text(direction)
                    Spacer()
                    if let first = lines.first { Text(String(first)) }
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(direction)
                    if let first = lines.first { Text(String(first)) }
                }
            }
            if lines.count > 1 { Text(String(lines[1])) }
        }
        .font(.subheadline).foregroundStyle(.secondary)
    }
}

private struct CityPicker: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var city: String
    @State private var keyword = ""

    private var results: [String] {
        keyword.isEmpty ? TransitClient.cities : TransitClient.cities.filter { $0.localizedCaseInsensitiveContains(keyword) }
    }

    var body: some View {
        List(results, id: \.self) { option in
            Button {
                city = option
                dismiss()
            } label: {
                HStack {
                    Text(option).foregroundStyle(.primary)
                    Spacer()
                    if city == option {
                        Image(systemName: "checkmark").accessibilityLabel("当前城市")
                    }
                }
                .frame(minHeight: 28)
            }
        }
        .navigationTitle("选择城市")
        .searchable(text: $keyword, prompt: "搜索城市名")
    }
}

private struct SearchView: View {
    private enum Mode: String, CaseIterable { case routes = "线路", stations = "站点" }

    private struct Request: Equatable {
        let mode: Mode
        let keyword: String
        let id = UUID()
    }

    let city: String
    @EnvironmentObject private var store: TransitStore
    @FocusState private var editing: Bool
    @State private var mode = Mode.routes
    @State private var keyword = ""
    @State private var request: Request?
    @State private var loading = false
    @State private var failed = false
    @State private var routes: [Route] = []
    @State private var stations: [Stop] = []

    var body: some View {
        List {
            Section {
                Picker("查询类型", selection: $mode) {
                    ForEach(Mode.allCases, id: \.self) { option in
                        Text(option.rawValue).tag(option)
                    }
                }
                .pickerStyle(.segmented)
                HStack {
                    TextField(mode == .routes ? "线路名或编号，例如 K3" : "公交站名，例如 高新区", text: $keyword)
                        .focused($editing)
                        .submitLabel(.search)
                        .onSubmit(submit)
                    Button("搜索", action: submit)
                        .disabled(keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            } header: { Text(city) }

            if loading {
                ProgressView("正在搜索…")
            } else if failed {
                QueryMessage(text: "查询失败，请检查网络。", retry: submit)
            } else if mode == .routes {
                ForEach(routes) { route in
                    NavigationLink {
                        RouteDetailView(city: city, route: route)
                    } label: {
                        RouteLabel(route: route)
                    }
                }
                if request != nil && routes.isEmpty { QueryMessage(text: "没有找到线路") }
            } else {
                ForEach(stations) { stop in
                    NavigationLink {
                        StationBoardView(city: city, stop: stop)
                    } label: {
                        Label(stop.name, systemImage: "mappin")
                    }
                }
                if request != nil && stations.isEmpty { QueryMessage(text: "没有找到站点") }
            }
        }
        .navigationTitle("搜索")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { editing = request == nil && keyword.isEmpty }
        .onChange(of: mode) { _ in submit() }
        .task(id: request) {
            if loading, let request { await load(request) }
        }
    }

    private func submit() {
        let term = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        routes = []
        stations = []
        failed = false
        if term.isEmpty {
            request = nil
            loading = false
        } else {
            editing = false
            loading = true
            request = Request(mode: mode, keyword: term)
        }
    }

    private func load(_ current: Request) async {
        do {
            switch current.mode {
            case .routes:
                let result = try await store.client.routes(city: city, keyword: current.keyword)
                if !Task.isCancelled { routes = result }
            case .stations:
                let result = try await store.client.searchStops(city: city, keyword: current.keyword)
                if !Task.isCancelled { stations = result }
            }
        } catch {
            if !Task.isCancelled { failed = true }
        }
        if !Task.isCancelled { loading = false }
    }
}

private struct NearbyView: View {
    let city: String
    @EnvironmentObject private var store: TransitStore
    @StateObject private var locator = NearbyLocator()
    @State private var stops: [Stop] = []
    @State private var state = "正在定位…"
    @State private var busy = true

    var body: some View {
        List {
            Section {
                if let message = locator.failure {
                    QueryMessage(text: message, retry: find)
                } else if busy {
                    ProgressView(state)
                } else if stops.isEmpty {
                    QueryMessage(text: state, retry: find)
                }
                ForEach(stops) { stop in
                    NavigationLink {
                        StationBoardView(city: city, stop: stop)
                    } label: {
                        HStack {
                            Label(stop.name, systemImage: "mappin")
                            Spacer()
                            if let distance = stop.meters {
                                Text("\(distance) 米").foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            } header: { Text(city) }
        }
        .navigationTitle("附近站点")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { Button("重新定位", action: find) }
        .onAppear {
            if locator.location == nil && locator.failure == nil { find() }
        }
        .onDisappear { locator.cancel() }
        .task(id: locator.location) {
            if busy, let location = locator.location { await load(location) }
        }
    }

    private func find() {
        stops = []
        busy = true
        state = "正在定位…"
        locator.request()
    }

    private func load(_ location: CLLocation) async {
        do {
            state = "正在查找附近站点…"
            let coordinate = location.coordinate
            let result = try await store.client.nearby(city: city, latitude: coordinate.latitude, longitude: coordinate.longitude)
            guard !Task.isCancelled else { return }
            stops = result
            state = "当前城市附近没有站点"
        } catch {
            guard !Task.isCancelled else { return }
            state = "查询失败，请检查网络。"
        }
        busy = false
    }
}

@MainActor
private final class NearbyLocator: NSObject, ObservableObject, CLLocationManagerDelegate {
    @Published private(set) var location: CLLocation?
    @Published private(set) var failure: String?
    private let manager = CLLocationManager()
    private var active = false
    private var waitingForPermission = false

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    func request() {
        cancel()
        location = nil
        failure = nil
        active = true
        updateAuthorization()
    }

    func cancel() {
        active = false
        waitingForPermission = false
        manager.stopUpdatingLocation()
    }

    private func updateAuthorization() {
        switch manager.authorizationStatus {
        case .notDetermined:
            waitingForPermission = true
            manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways:
            manager.requestLocation()
        default:
            active = false
            failure = "请在系统设置中允许「候车」使用位置。"
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if active && waitingForPermission && manager.authorizationStatus != .notDetermined {
            waitingForPermission = false
            updateAuthorization()
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard active else { return }
        active = false
        location = locations.last
        if location == nil { failure = "未取得当前位置，请重试。" }
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard active else { return }
        active = false
        failure = "定位失败，请检查系统定位后重试。"
    }
}

private struct StationBoardView: View {
    let city: String
    let stop: Stop
    @EnvironmentObject private var store: TransitStore
    @State private var lines: [StopRoute] = []
    @State private var loading = true
    @State private var failed = false

    var body: some View {
        List {
            Section {
                if loading {
                    ProgressView("正在查询途经线路…")
                } else if failed {
                    Text(lines.isEmpty ? "查询失败，请下拉重试。" : "刷新失败，以下为旧预报。请下拉重试。")
                        .font(.subheadline).foregroundStyle(.orange)
                } else if lines.isEmpty {
                    QueryMessage(text: "暂无途经线路")
                }
            } header: { Text(city) }
            ForEach(groups, id: \.name) { group in
                Section {
                    ForEach(group.lines) { line in
                        NavigationLink {
                            RouteDetailView(city: city, route: line.route, boarding: line.stop)
                        } label: {
                            HStack {
                                RouteLabel(route: line.route)
                                Spacer()
                                let preview = line.preview.isEmpty ? "暂无到站预报" : line.preview
                                VStack(alignment: .trailing, spacing: 2) {
                                    if failed { Text("旧预报").font(.caption).foregroundStyle(.orange) }
                                    Text(preview)
                                        .font(.subheadline.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(failed ? Color.secondary : PredictionLabel.color(for: preview))
                                        .multilineTextAlignment(.trailing)
                                }
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle(stop.name)
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
    }

    private var groups: [(name: String, lines: [StopRoute])] {
        let grouped = Dictionary(grouping: lines) { $0.route.name }
        return grouped.keys.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
            .map { ($0, grouped[$0] ?? []) }
    }

    private func load() async {
        do {
            let result = try await store.client.stopRoutes(city: city, stop: stop)
            guard !Task.isCancelled else { return }
            lines = result
            failed = false
        } catch {
            guard !Task.isCancelled else { return }
            failed = true
        }
        loading = false
    }
}

private struct RouteLabel: View {
    let route: Route

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(route.name).font(.headline)
            Text(route.heading).font(.subheadline).foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }
}
