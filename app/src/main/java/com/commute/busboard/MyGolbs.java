package com.commute.busboard;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class MyGolbs extends TransitSource {
    private static final String ORIGIN = "https://h5.mygolbs.com";

    @Override List<Route> routes(String city, String keyword) throws IOException, JSONException {
        Map<String, Route> result = new LinkedHashMap<>();
        for (String query : queries(city, keyword)) {
            for (Route route : parseRoutes(post("119", city, "KEY", query), query)) result.put(route.id, route);
        }
        return new ArrayList<>(result.values());
    }

    @Override List<Stop> stops(String city, Route route) throws IOException, JSONException {
        return parseStops(post("103", city, "LINENAME", route.name, "DIRECTION", route.direction));
    }

    @Override List<Stop> searchStops(String city, String keyword) throws IOException, JSONException {
        Map<String, Stop> result = new LinkedHashMap<>();
        for (String query : queries(city, keyword)) {
            for (Stop stop : parseStations(array(post("110", city, "KEYWORD", query), "busstations"))) {
                String key = searchKey(stop.name);
                if (!result.containsKey(key)) result.put(key, stop);
            }
        }
        return new ArrayList<>(result.values());
    }

    private static Set<String> queries(String city, String keyword) {
        String primary = searchKey(keyword);
        if (city.equals("南平市") && primary.equals("建阳区")) primary = "建阳";
        Set<String> variants = new LinkedHashSet<>();
        variants.add(primary);
        variants.add(primary.toLowerCase(Locale.ROOT));
        if (!keyword.equals("建阳区") || !city.equals("南平市")) variants.add(keyword.trim());
        return variants;
    }

    @Override List<Stop> nearby(String city, double lat, double lon) throws IOException, JSONException {
        double[] location = Coordinates.wgsToGcj(lat, lon);
        JSONArray rows = array(post("106", city, "LAT", Double.toString(location[0]),
                "LNG", Double.toString(location[1])), "data");
        List<Stop> stops = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || field(row, "name").isEmpty()) continue;
            stops.add(new Stop(field(row, "name"), 0, "", "", row.optDouble("lat"),
                    row.optDouble("lon"), row.optInt("dis", -1)));
        }
        return stops;
    }

    @Override List<StopRoute> stopRoutes(String city, Stop stop) throws IOException, JSONException {
        // With coordinates CMD 115 narrows to a single physical platform, even with ALL=1.
        JSONArray rows = array(post("115", city, "STATIONNAME", stop.name, "ALL", "1"), "data");
        List<StopRoute> result = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            Route route = parseRoute(row);
            if (route == null || row.optInt("stationOrder") <= 0) continue;
            String status = field(row, "neartext");
            String distance = field(row, "neardis");
            String estimate = combine(status, distance);
            int separator = distance.indexOf('/');
            if (separator > 0 && distance.substring(0, separator).contains("分钟")) {
                String time = distance.substring(0, separator).trim();
                String meters = distance.substring(separator + 1).trim();
                estimate = status.contains("到站") ? status + "\n" + combine(time, meters)
                        : time + "\n" + combine(status, meters);
            }
            if (estimate.isEmpty()) estimate = field(row, "neartime");
            result.add(new StopRoute(new Stop(stop.name, row.optInt("stationOrder")), route, estimate));
        }
        return result;
    }

    @Override Arrival arrival(String city, Route route, Stop stop) throws IOException, JSONException {
        JSONObject response = post("104", city, "LINENAME", route.name, "DIRECTION", route.direction,
                "STATIONORDER", Integer.toString(stop.order));
        return parseArrival(response, stop.order);
    }

    private JSONObject post(String command, String city, String... parameters)
            throws IOException, JSONException {
        StringBuilder form = new StringBuilder();
        append(form, "CMD", command);
        append(form, "CITYNAME", city);
        append(form, "CITYKEY", "");
        for (int index = 0; index < parameters.length; index += 2) {
            append(form, parameters[index], parameters[index + 1]);
        }
        byte[] body = form.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(ORIGIN + "/ApiData.do").openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(9000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Origin", ORIGIN);
            connection.setRequestProperty("Referer", ORIGIN + "/");
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            JSONObject json = new JSONObject(read(connection));
            if (json.optInt("status") != 1) throw new IOException("查询服务暂未返回结果");
            return json;
        } finally {
            connection.disconnect();
        }
    }

    private static void append(StringBuilder form, String name, String value) throws IOException {
        if (form.length() > 0) form.append('&');
        form.append(name).append('=').append(URLEncoder.encode(value, "UTF-8"));
    }

    static List<Route> parseRoutes(JSONObject json, String keyword) {
        List<Route> routes = new ArrayList<>();
        JSONArray rows = json.optJSONArray("buslines");
        if (rows == null) return routes;
        for (int i = 0; i < rows.length(); i++) {
            Route route = parseRoute(rows.optJSONObject(i));
            if (route != null) routes.add(route);
        }
        String query = keyword.toLowerCase(Locale.ROOT);
        Collections.sort(routes, (first, second) -> Integer.compare(rank(first.name, query), rank(second.name, query)));
        return routes;
    }

    private static Route parseRoute(JSONObject row) {
        if (row == null) return null;
        String name = field(row, "lineName");
        String direction = field(row, "upperOrDown");
        if (name.isEmpty() || direction.isEmpty()) return null;
        return new Route(name, direction, field(row, "from"), field(row, "to"));
    }

    static List<Stop> parseStations(JSONArray rows) {
        List<Stop> stops = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || field(row, "stationName").isEmpty()) continue;
            double lat = row.optDouble("station_lat");
            double lon = row.optDouble("station_lon");
            stops.add(new Stop(field(row, "stationName"), 0, "", "", lat == 0 ? Double.NaN : lat,
                    lon == 0 ? Double.NaN : lon, row.optInt("dist", row.optInt("distance", -1))));
        }
        return stops;
    }

    private static int rank(String name, String query) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals(query) || lower.equals(query + "路")) return 0;
        return lower.startsWith(query) ? 1 : 2;
    }

    static List<Stop> parseStops(JSONObject json) {
        List<Stop> stops = new ArrayList<>();
        JSONArray rows = json.optJSONArray("data");
        if (rows == null) return stops;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item == null) continue;
            String name = field(item, "stationName");
            if (name.isEmpty()) name = field(item, "showName");
            int order = item.optInt("stationOrder");
            if (!name.isEmpty() && order > 0) stops.add(new Stop(name, order, "", "",
                    item.optDouble("station_lat"), item.optDouble("station_lon"), -1));
        }
        return stops;
    }

    static Arrival parseArrival(JSONObject json, int stopOrder) {
        if (json.optInt("runState") == 1) return new Arrival("线路已停运", "");
        if (json.optInt("hasReal", 1) == 0) return new Arrival("未开通实时查询", "");
        String plan = field(json, "planTime");
        String departure = plan.isEmpty() ? "" : "起点预计 " + plan + " 发车";
        JSONArray estimates = json.optJSONArray("routeOnStationRTimeInfoList");
        List<Arrival> arrivals = new ArrayList<>(2);
        List<Vehicle> vehicles = parseVehicles(json);
        boolean arrived = arrivedAt(json, stopOrder);
        boolean waiting = false;
        if (estimates != null) {
            for (int i = 0; i < estimates.length() && arrivals.size() < 2; i++) {
                JSONObject item = estimates.optJSONObject(i);
                if (item == null) continue;
                String tip = field(item, "busToStationTips");
                if (tip.contains("等待发车") || tip.contains("未发车")) {
                    waiting = true;
                    continue;
                }
                int stations = item.optInt("busToStationCount", 0);
                if (stations < 0) continue;
                Arrival estimate = vehicle(item, tip, stations);
                if (!estimate.headline.isEmpty()) arrivals.add(estimate);
            }
        }
        if (!arrivals.isEmpty()) {
            Arrival first = arrivals.get(0);
            String detail = first.detail;
            if (arrivals.size() > 1) {
                Arrival next = arrivals.get(1);
                String nextLine = "下一班 " + combine(next.headline, next.detail);
                detail = detail.isEmpty() ? nextLine : detail + "\n" + nextLine;
            }
            return new Arrival(arrived ? "已到站" : first.headline, detail,
                    first.seconds, arrived || first.approaching, vehicles);
        }
        if (arrived) return new Arrival("已到站", "", 0, true, vehicles);
        return new Arrival(waiting ? "等待发车" : "暂无实时车辆", departure, -1, false, vehicles);
    }

    private static boolean arrivedAt(JSONObject json, int stopOrder) {
        JSONArray states = json.optJSONArray("data");
        if (states != null) {
            for (int i = 0; i < states.length(); i++) {
                JSONObject item = states.optJSONObject(i);
                // Arrival states use zero-based indexes while the request uses one-based orders.
                if (item != null && item.optInt("index", -1) == stopOrder - 1 && item.optInt("arrive") > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Vehicle> parseVehicles(JSONObject json) {
        List<Vehicle> vehicles = new ArrayList<>();
        JSONArray rows = array(json, "list");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item == null || item.optInt("index", -1) < 0) continue;
            int order = item.optInt("index") + 1;
            boolean parked = item.has("statusType") ? "0".equals(field(item, "statusType")) : arrivedAt(json, order);
            vehicles.add(new Vehicle(field(item, "busNumber"), field(item, "stationName"), order,
                    item.optDouble("bus_lat"), item.optDouble("bus_lng"), parked));
        }
        return vehicles;
    }

    private static Arrival vehicle(JSONObject item, String tip, int stations) {
        if (tip.contains("已到站") || tip.contains("已进站")) {
            return new Arrival("已到站", "", 0, true, Collections.emptyList());
        }
        if (tip.contains("即将到站") || tip.contains("进站中")) {
            return new Arrival(tip, "", -1, true, Collections.emptyList());
        }
        String time = field(item, "busToStationTimeTips");
        String distance = field(item, "busToStationDistanceTips");
        double minutes = item.optDouble("busToStationTime");
        int meters = item.optInt("busToStationDistance", 0);
        if (time.isEmpty() && minutes > 0) time = (int) Math.ceil(minutes) + "分钟";
        if (distance.isEmpty() && meters > 0) distance = meters + "米";
        if (distance.equals("0米")) distance = "";
        String stops = tip.isEmpty() && stations > 0 ? stations + "站" : tip;
        if (!time.isEmpty()) {
            int seconds = minutes > 0 ? (int) Math.ceil(minutes * 60) : -1;
            if (time.equals("小于1分钟")) seconds = 45;
            else if (time.matches("[0-9]{1,3}\\s*分钟")) seconds = Integer.parseInt(time.split("\\s*分钟")[0]) * 60;
            return new Arrival(time, combine(stops, distance), seconds,
                    ArrivalRules.isEtaImminent(seconds), Collections.emptyList());
        }
        if (!stops.isEmpty()) return new Arrival(stops, distance);
        return new Arrival(distance, "");
    }

}
