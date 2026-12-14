import Foundation

@main
struct TransitChecks {
    static func main() throws {
        let detail: TransitRecord = [
            "firstLast": [["first": "07:40", "last": "23:00"]],
            "planTime": "0"
        ]
        let scheduled = DepartureSchedule.myGolbs(city: "南平市", detail: detail, departures: [
            "special": "1", "nextTime": "08:20",
            "list": [["group": "早间", "times": [
                ["time": "07:40"], ["time": "08:20", "isDelete": 1], ["time": "0"]
            ]]]
        ])
        precondition(scheduled.kind == .planned)
        precondition(scheduled.first == "07:40" && scheduled.last == "23:00" && scheduled.next == "08:20")
        precondition(scheduled.groups[0].rows.map(\.time) == ["07:40", "08:20"])
        precondition(scheduled.groups[0].rows.last?.note == "停发")
        let mixed = DepartureSchedule.Group(title: "", rows: [
            .init(time: "07:40"), .init(time: "08:00"), .init(time: "08:20", note: "停发"),
            .init(time: "08:30", note: "区间车"), .init(time: "08:50")
        ])
        precondition(mixed.displayRows.map(\.count) == [2, 1, 1, 1])
        precondition(mixed.displayRows.flatMap { $0 }.map(\.time) == mixed.rows.map(\.time))

        let history = DepartureSchedule.chelaile(detail: ["line": ["firstTime": "06:20", "lastTime": "21:30"]],
            departures: ["timeTableType": 2, "timetable": [
                "depTitle": "历史班次首站发车时间", "nearDepTime": "06:42",
                "timetable": [["fTime": "06:20", "eTime": "10:00",
                               "schedules": [["time": "06:20"], ["time": "06:42"]]]]
            ]])
        precondition(history.kind == .historical && history.next == nil)
        precondition(history.groups[0].rows.count == 2)
        let interval = DepartureSchedule.chelaile(detail: [:], departures: [
            "timeTableType": 2, "timetable": ["timetable": [["depInterval": 19]]]
        ])
        precondition(interval.kind == .interval && interval.groups[0].interval == "约 19 分钟一班")
        let hoursOnly = DepartureSchedule.myGolbs(city: "南平市", detail: detail, departures: nil)
        precondition(hoursOnly.kind == .unpublished && hoursOnly.groups.isEmpty && hoursOnly.next == nil)

        let arrival = TransitClient.myGolbsArrival([
            "list": [["index": 1, "busNumber": "A1", "statusType": 2]],
            "routeOnStationRTimeInfoList": [["busToStationCount": 1, "busToStationTime": 2]]
        ], stopOrder: 3)
        precondition(arrival.seconds == 120 && arrival.shouldNotify)
        precondition(arrival.vehicles.first?.order == 2)
        let arrived = ChelaileClient.parseArrival(["buses": [["order": 3, "state": 1]]], targetOrder: 3)
        precondition(arrived.headline == "已到站" && arrived.seconds == 0 && arrived.shouldNotify)
        let away = ChelaileClient.parseArrival(["buses": [["order": 2, "state": 1]]], targetOrder: 3)
        precondition(!away.shouldNotify)
        checkReverseDirectionAndFreshness()
        print("iOS transit and timetable checks passed")
    }

    static func checkReverseDirectionAndFreshness() {
        let outbound = Route(id: "1", name: "K3", from: "甲站", to: "乙站", direction: "0")
        let branch = Route(id: "2", name: "K3", from: "丙站", to: "甲站", direction: "1")
        let inbound = Route(id: "3", name: "ｋ３", from: "乙站", to: "甲站", direction: "0")
        precondition(outbound.reverseDirections(in: [outbound, branch, inbound, inbound]) == [inbound])
        precondition(outbound.reverseDirections(in: [outbound]).isEmpty)
        let newerStop = Stop(id: "8", name: "中途站", order: 8)
        let oldStop = Stop(id: "3", name: "中途站", order: 3)
        precondition(Stop.unique(named: nil, in: [newerStop]) == nil)
        precondition(Stop.unique(named: "中途站", in: [newerStop]) == newerStop)
        precondition(Stop.unique(named: "中途站", in: [oldStop, newerStop]) == nil)
        let checkedAt = Date(timeIntervalSince1970: 1_000)
        precondition(!PredictionFreshness.isOld(checkedAt: checkedAt, live: true, now: checkedAt + 119))
        precondition(PredictionFreshness.isOld(checkedAt: checkedAt, live: true, now: checkedAt + 120))
        precondition(PredictionFreshness.isOld(checkedAt: checkedAt, live: true, now: checkedAt - 1))
        precondition(PredictionFreshness.isOld(checkedAt: checkedAt, live: false, now: checkedAt))
    }
}
