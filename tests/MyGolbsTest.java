package com.commute.busboard;

import org.json.JSONObject;

import java.util.List;

public final class MyGolbsTest {
    public static void main(String[] args) throws Exception {
        var routes = MyGolbs.parseRoutes(new JSONObject("{\"status\":\"1\",\"buslines\":["
                + "{\"lineName\":\"101路\",\"upperOrDown\":\"2\",\"to\":\"甲\"},"
                + "{\"lineName\":\"1路\",\"upperOrDown\":1,\"to\":\"乙\"}]}"), "1");
        equal("1路", routes.get(0).name);
        equal("1", routes.get(0).direction);

        var stops = MyGolbs.parseStops(new JSONObject("{\"data\":[{\"showName\":\"梧村车站 ︵ 外道①站台 ︶ \","
                + "\"stationName\":\"梧村车站（外道①站台）\",\"stationOrder\":2}]}"));
        equal("梧村车站（外道①站台）", stops.get(0).name);
        equal(2, stops.get(0).order);

        var arrival = MyGolbs.parseArrival(new JSONObject("{\"hasReal\":1,\"runState\":0,"
                + "\"routeOnStationRTimeInfoList\":[{\"busToStationCount\":2,\"busToStationTime\":6.0,"
                + "\"busToStationTimeTips\":\"7分钟\",\"busToStationTips\":\"2站\","
                + "\"busToStationDistanceTips\":\"1.1公里\"}]}"), 4);
        equal("7分钟", arrival.headline);
        equal("2站 · 1.1公里", arrival.detail);

        var arrived = MyGolbs.parseArrival(new JSONObject("{\"routeOnStationRTimeInfoList\":["
                + "{\"busToStationCount\":0,\"busToStationTime\":0,\"busToStationDistance\":0,"
                + "\"busToStationTips\":\"已到站\",\"busToStationTimeTips\":\"小于1分钟\"},"
                + "{\"busToStationCount\":3,\"busToStationTimeTips\":\"9分钟\"}]}"), 4);
        equal("已到站", arrived.headline);
        equal("下一班 9分钟 · 3站", arrived.detail);
        equal("线路已停运", parseHeadline("{\"runState\":1,\"hasReal\":0}"));
        equal("未开通实时查询", parseHeadline("{\"hasReal\":0}"));
        equal("等待发车", parseHeadline("{\"routeOnStationRTimeInfoList\":[{\"busToStationTips\":\"等待发车\","
                + "\"busToStationCount\":-1,\"busToStationTime\":0}]}"));
        equal("暂无实时车辆", parseHeadline("{\"hasReal\":1,\"routeOnStationRTimeInfoList\":[]}"));
        equal("已到站", parseHeadline("{\"hasReal\":1,\"data\":[{\"index\":3,\"arrive\":1}]}"));
        equal("暂无实时车辆", parseHeadline("{\"hasReal\":1,\"data\":[{\"index\":4,\"arrive\":1}]}"));
        equal("5分钟", parseHeadline("{\"routeOnStationRTimeInfoList\":[{\"busToStationTimeTips\":\"5分钟\"}]}"));

        if (args.length > 0 && args[0].equals("--live")) {
            MyGolbs api = new MyGolbs();
            List<MyGolbs.Route> results = api.routes("厦门市", "1路");
            MyGolbs.Route route = results.stream().filter(r -> r.name.equals("1路") && r.direction.equals("1"))
                    .findFirst().orElseThrow();
            MyGolbs.Stop stop = api.stops("厦门市", route).stream().filter(s -> s.name.equals("文灶站"))
                    .findFirst().orElseThrow();
            var live = api.arrival("厦门市", route, stop);
            System.out.printf("厦门市 %s → %s / %s：%s %s%n", route.name, route.to, stop.name,
                    live.headline, live.detail);
        }
        System.out.println("MyGolbs contract tests passed");
    }

    private static String parseHeadline(String json) throws Exception {
        return MyGolbs.parseArrival(new JSONObject(json), 4).headline;
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
