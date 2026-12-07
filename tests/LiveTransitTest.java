package com.commute.busboard;

import java.util.Base64;
import java.util.Collections;
import java.util.List;

import com.commute.busboard.TransitSource.Arrival;
import com.commute.busboard.TransitSource.Route;
import com.commute.busboard.TransitSource.Stop;
import com.commute.busboard.TransitSource.StopRoute;
import com.commute.busboard.TransitSource.Timetable;

public final class LiveTransitTest {
    public static void main(String[] args) throws Exception {
        MyGolbs mygolbs = new MyGolbs();
        verify(mygolbs, "南平市", "掌上公交");
        verify(new Chelaile(Collections.singletonMap("南平", "205"), Base64.getDecoder()::decode), "南平", "车来了");
        verifyJianyang(mygolbs);
    }

    private static void verifyJianyang(TransitSource source) throws Exception {
        List<Route> lower = source.routes("南平市", "k3");
        List<Route> upper = source.routes("南平市", "K3");
        Route route = lower.stream().filter(r -> r.name.equals("K3路（建阳）") && r.direction.equals("1"))
                .findFirst().orElseThrow(() -> new AssertionError("Lowercase k3 did not find 建阳K3"));
        if (!lower.stream().map(r -> r.id).collect(java.util.stream.Collectors.toSet())
                .equals(upper.stream().map(r -> r.id).collect(java.util.stream.Collectors.toSet()))) {
            throw new AssertionError("k3/K3 returned different itineraries");
        }
        List<Stop> stations = source.stops("南平市", route);
        Stop stop = stations.stream().filter(s -> s.name.equals("法治公园")).findFirst().orElseThrow();
        Arrival arrival = source.arrival("南平市", route, stop);
        if (arrival.headline.isEmpty() || arrival.headline.equals("未开通实时查询")) {
            throw new AssertionError("Missing Jianyang realtime state");
        }
        List<Stop> nearby = source.nearby("南平市", 27.329, 118.119);
        if (nearby.isEmpty() || nearby.get(0).meters < 0 || nearby.get(0).meters > 2_000) {
            throw new AssertionError("Missing Jianyang nearby coverage");
        }
        System.out.printf("建阳 K3 小写/大写一致 | %d 站 | %s %s | %d 辆实时车辆 | 建阳附近 %d 站%n",
                stations.size(), stop.name, arrival.headline, arrival.vehicles.size(), nearby.size());
        for (Route direction : lower) {
            if (direction.name.equals("K3路（建阳）")) verifyTimetable(source, "南平市", direction);
        }
    }

    private static void verify(TransitSource source, String city, String label) throws Exception {
        List<Stop> byName = source.searchStops(city, "高新区");
        Stop district = byName.stream().filter(stop -> stop.name.equals("高新区")).findFirst().orElseThrow();
        List<Stop> nearby = source.nearby(city, 26.594756, 118.128678);
        Stop nearbyDistrict = nearby.stream().filter(stop -> stop.name.equals("高新区") && stop.meters >= 0)
                .findFirst().orElseThrow(() -> new AssertionError(label + " nearby did not include 高新区"));
        List<StopRoute> service = source.stopRoutes(city, district);
        List<StopRoute> nearbyService = source.stopRoutes(city, nearbyDistrict);
        bothDirections(label + " (station search)", service);
        bothDirections(label + " (nearby)", nearbyService);
        Route route = source.routes(city, "1路").stream().filter(line -> line.name.equals("1路")
                && line.to.equals("西芹新亭社区")).findFirst().orElseThrow();
        List<Stop> stops = source.stops(city, route);
        Stop stop = stops.stream().filter(item -> item.name.equals("娃哈哈幼儿园")).findFirst().orElseThrow();
        Arrival arrival = source.arrival(city, route, stop);
        if (arrival.headline.isEmpty()) throw new AssertionError(label + " missing realtime state");
        long positioned = arrival.vehicles.stream().filter(bus -> Coordinates.valid(bus.lat, bus.lon)).count();
        System.out.printf("%s · %s | %d 个附近站点 | 高新区 %d 条线路方向（附近入口） | 1路 %d 站 | 娃哈哈幼儿园 %s %s | %d 辆带定位%n",
                label, city, nearby.size(), nearbyService.size(), stops.size(), arrival.headline,
                arrival.detail.replace('\n', ' '), positioned);
        verifyTimetable(source, city, route);
    }

    private static void verifyTimetable(TransitSource source, String city, Route route) throws Exception {
        Timetable timetable = source.timetable(city, route);
        int departures = timetable.groups.stream().mapToInt(group -> group.departures.size()).sum();
        if (timetable.windows.isEmpty() || departures == 0) {
            throw new AssertionError("Missing origin timetable for " + route.name + " " + route.heading());
        }
        System.out.printf("%s %s | 首班 %s 末班 %s | %s %d 班%n", route.name, route.heading(),
                timetable.windows.get(0).first, timetable.windows.get(0).last, timetable.kind, departures);
    }

    private static void bothDirections(String label, List<StopRoute> services) {
        for (String destination : List.of("西芹新亭社区", "爱尚生活城（文化广场）")) {
            if (services.stream().noneMatch(line -> line.route.name.equals("1路") && line.route.to.equals(destination))) {
                throw new AssertionError(label + " station board missing 1路 → " + destination);
            }
        }
    }
}
