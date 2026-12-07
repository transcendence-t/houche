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
        System.out.println("Transit models and arrival rules passed");
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
