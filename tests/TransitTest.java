package com.commute.busboard;

import org.json.JSONObject;

public final class TransitTest {
    public static void main(String[] args) throws Exception {
        var live = MyGolbs.parseArrival(new JSONObject("{\"data\":[{\"index\":14,\"arrive\":1}],"
                + "\"list\":[{\"index\":14,\"busNumber\":\"BUS\",\"bus_lat\":26.59,\"bus_lng\":118.13}],"
                + "\"routeOnStationRTimeInfoList\":[{\"busToStationCount\":0,\"busToStationTimeTips\":\"小于1分钟\"}]}"), 15);
        equal("已到站", live.headline);
        equal(15, live.vehicles.get(0).order);
        equal(true, live.shouldNotify());
        var moving = MyGolbs.parseArrival(new JSONObject("{\"list\":[{\"index\":2,\"statusType\":\"2\"},"
                + "{\"index\":3,\"statusType\":\"0\"}]}"), 4);
        equal(3, moving.vehicles.get(0).order);
        equal(false, moving.vehicles.get(0).arrived);
        equal(true, moving.vehicles.get(1).arrived);
        var parked = Chelaile.parseArrival(new JSONObject("{\"buses\":[{\"order\":5,\"state\":1}]}"), 5);
        equal(true, parked.vehicles.get(0).arrived);
        var timeline = new VehicleTimeline(java.util.Arrays.asList(new TransitSource.Stop("始发站", 1),
                new TransitSource.Stop("中途站", 3), new TransitSource.Stop("下一站", 4)), moving.vehicles);
        equal(1, timeline.at(3).inbound);
        equal("始发站", timeline.at(3).previous.name);
        equal(0, timeline.at(3).parked);
        equal(0, timeline.at(4).inbound);
        equal(1, timeline.at(4).parked);
        equal(0, timeline.at(1).inbound);

        var reply = new JSONObject("{\"buses\":[{\"order\":16,\"busId\":\"passed\","
                + "\"travels\":[{\"order\":15,\"travelTime\":30}]},{\"order\":14,\"busId\":\"next\","
                + "\"travels\":[{\"order\":30,\"travelTime\":12},{\"order\":15,\"travelTime\":180}]}]}");
        var che = Chelaile.parseArrival(reply, 15);
        equal("3 分钟", che.headline);
        equal(2, che.vehicles.size());
        equal(false, che.shouldNotify());
        var scheduled = Chelaile.parseArrival(new JSONObject("{\"preStartTime\":\"18:33\",\"seconds\":5}"), 15);
        equal(false, scheduled.shouldNotify());
        equal(false, TransitSource.ArrivalRules.isEtaImminent(0));
        equal(true, TransitSource.ArrivalRules.isEtaImminent(45));
        equal(false, TransitSource.ArrivalRules.isEtaImminent(46));
        timetableContracts();
        reverseDirectionContracts();
        System.out.println("Transit models, arrival rules and timetables passed");
    }

    private static void reverseDirectionContracts() {
        var outbound = new TransitSource.Route("K3", "0", "甲站", "乙站");
        var branch = new TransitSource.Route("K3", "1", "丙站", "甲站", "branch");
        var inbound = new TransitSource.Route("ｋ３", "1", "乙站", "甲站");
        equal(java.util.Arrays.asList(inbound),
                outbound.reverseCandidates(java.util.Arrays.asList(outbound, branch, inbound, inbound)));
        equal(java.util.Collections.emptyList(),
                outbound.reverseCandidates(java.util.Arrays.asList(outbound)));
        var newStop = new TransitSource.Stop("中途站", 8);
        equal(newStop, TransitSource.Stop.uniqueNamed("中途站",
                java.util.Arrays.asList(newStop, new TransitSource.Stop("别站", 3))));
        equal(null, TransitSource.Stop.uniqueNamed("中途站",
                java.util.Arrays.asList(new TransitSource.Stop("中途站", 3), newStop)));
        equal(false, TransitSource.Arrival.expired(1_000_000L, 1_119_999L));
        equal(true, TransitSource.Arrival.expired(1_000_000L, 1_120_000L));
        equal(true, TransitSource.Arrival.expired(1_000_000L, 999_999L));
    }

    private static void timetableContracts() throws Exception {
        var route = new JSONObject("{\"firstLast\":[{\"first\":\"07:40\",\"last\":\"23:00\"}],\"planTime\":\"10:11\"}");
        var departures = new JSONObject("{\"special\":\"1\",\"nextTime\":\"10:32\",\"list\":[{"
                + "\"group\":\"10:00~16:00\",\"times\":[{\"time\":\"10:11\",\"isDelete\":1,\"noteText\":\"停发\"},"
                + "{\"time\":\"10:32\"},{\"time\":\"--:--\"}]}]}");
        var planned = MyGolbs.parseTimetable("南平市", route, departures);
        equal(TransitSource.Timetable.Kind.PLANNED, planned.kind);
        equal("07:40", planned.windows.get(0).first);
        equal("23:00", planned.windows.get(0).last);
        equal("10:32", planned.next);
        equal("10:00~16:00", planned.groups.get(0).title);
        var trips = planned.groups.get(0).departures;
        equal(2, trips.size());
        equal(true, trips.get(0).cancelled);
        equal("停发", trips.get(0).note);
        equal("10:32", trips.get(1).time);
        equal(TransitSource.Timetable.Kind.PREDICTED, MyGolbs.parseTimetable("泉州市", route, departures).kind);
        var unpublished = MyGolbs.parseTimetable("南平市", route, null);
        equal(TransitSource.Timetable.Kind.UNPUBLISHED, unpublished.kind);
        equal("10:11", unpublished.next);
        equal(0, unpublished.groups.size());

        var line = new JSONObject("{\"line\":{\"firstTime\":\"06:20\",\"lastTime\":\"21:30\"}}");
        var historicResponse = new JSONObject("{\"timeTableType\":2,\"timetable\":{"
                + "\"depTitle\":\"历史班次首站发车时间\",\"nearDepTime\":\"0\","
                + "\"timetable\":[{\"fTime\":\"06:20\",\"eTime\":\"10:00\","
                + "\"schedules\":[{\"time\":\"06:24\"},{\"time\":\"06:42\"}],\"times\":[\"06:24\"]}]}}");
        var historical = Chelaile.parseTimetable(line, historicResponse);
        equal(TransitSource.Timetable.Kind.HISTORICAL, historical.kind);
        equal("06:20", historical.windows.get(0).first);
        equal("21:30", historical.windows.get(0).last);
        equal("", historical.next);
        equal("06:20 – 10:00", historical.groups.get(0).title);
        equal("06:42", historical.groups.get(0).departures.get(1).time);
        var interval = Chelaile.parseTimetable(line, new JSONObject("{\"timeTableType\":2}"));
        equal(TransitSource.Timetable.Kind.INTERVAL, interval.kind);
        equal(0, interval.groups.size());
        equal("21:30", interval.windows.get(0).last);
        var prediction = Chelaile.parseTimetable(line, new JSONObject("{\"timeTableType\":1,\"timetable\":{"
                + "\"depTitle\":\"首站发车预测\",\"nearDepTime\":\"19:54\",\"timetable\":[{\"fTime\":\"19:00\","
                + "\"eTime\":\"20:00\",\"depInterval\":12,\"times\":[\"19:42\",\"19:54\"]}]}}"));
        equal(TransitSource.Timetable.Kind.PREDICTED, prediction.kind);
        equal("19:54", prediction.next);
        equal(12, prediction.groups.get(0).headwayMinutes);
        equal("19:42", prediction.groups.get(0).departures.get(0).time);
    }

    private static void equal(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
