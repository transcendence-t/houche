package com.commute.busboard;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

// Anonymous transport adapted from chelaile-mcp (MIT, see licenses/chelaile-mcp.txt).
final class Chelaile extends TransitSource {
    private static final String BASE_URL = "https://web.chelaile.net.cn/api/bus/";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781(0x6700143B) "
            + "NetType/WIFI MiniProgramEnv/Windows WindowsWechat/WMPF WindowsWechat(0x63090a13) "
            + "UnifiedPCWindowsWechat(0xf254160a) XWEB/18055";
    private static final String[] DEFAULTS = {"s", "h5", "wxs", "wx_app", "sign", "1", "h5RealData", "1",
            "v", "3.11.28", "src", "weixinapp_cx", "ctm_mp", "mp_wx", "vc", "2", "favoriteGray", "1",
            "gpstype", "wgs", "geo_type", "wgs", "scene", "1256"};

    interface Decoder { byte[] decode(String value); }

    private final Map<String, String> cities;
    private final Decoder decoder;

    Chelaile(Map<String, String> cities, Decoder decoder) {
        this.cities = cities;
        this.decoder = decoder;
    }

    @Override List<Route> routes(String city, String keyword) throws IOException, JSONException {
        JSONArray rows = array(search(city, keyword), "lines");
        List<Route> routes = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            Route route = parseRoute(rows.optJSONObject(i));
            if (route != null) routes.add(route);
        }
        return routes;
    }

    @Override List<Stop> searchStops(String city, String keyword) throws IOException, JSONException {
        return physicalStops(array(search(city, keyword), "stations"), false);
    }

    private JSONObject search(String city, String keyword) throws IOException, JSONException {
        return request("query!nSearch.action", city, "key", searchKey(keyword), "supportPhyStn", "true")
                .getJSONObject("result");
    }

    @Override List<Stop> nearby(String city, double lat, double lon) throws IOException, JSONException {
        String y = Double.toString(lat), x = Double.toString(lon);
        return physicalStops(array(request("stop!encryptedHomePage.action", city, "localCityId", "undefined",
                "lat", y, "lng", x, "geo_lat", y, "geo_lng", x, "type", "5", "permission", "0"), "nearSts"), true);
    }

    private static List<Stop> physicalStops(JSONArray rows, boolean nearby) {
        List<Stop> result = new ArrayList<>();
        Set<String> groups = new LinkedHashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optInt("subwayV2") == 1 || row.optInt("isSubway") == 1) continue;
            String id = field(row, "physicalStId");
            String name = field(row, "sn");
            if (id.isEmpty() || name.isEmpty()) continue;
            int distance = nearby ? row.optInt("distance", -1) : -1;
            if (nearby && distance < 0) continue;
            String group = field(row, "namesakeStId");
            if (!groups.add(group.isEmpty() ? id : group)) continue;
            result.add(new Stop(name, 0, id, group, Double.NaN, Double.NaN, distance));
        }
        return result;
    }

    @Override List<StopRoute> stopRoutes(String city, Stop stop) throws IOException, JSONException {
        JSONArray stations = stationPlatforms(city, stop.id, stop.groupId);
        Map<String, StopRoute> result = new LinkedHashMap<>();
        Map<String, String> otherPlatforms = new LinkedHashMap<>();
        Set<String> loadedPlatforms = new LinkedHashSet<>();
        loadedPlatforms.add(stop.id);
        // Sibling platforms usually have placeholder lines in the initial response.
        for (int s = 0; s < stations.length(); s++) {
            JSONObject platform = stations.optJSONObject(s);
            if (platform == null) continue;
            String id = field(platform, "physicalStId");
            String group = field(platform, "namesakeStId");
            if (!group.isEmpty() && !stop.groupId.isEmpty() && !group.equals(stop.groupId)) continue;
            if (addStationRoutes(platform, stop, result)) loadedPlatforms.add(id);
            else if (!id.isEmpty()) otherPlatforms.put(id, group.isEmpty() ? stop.groupId : group);
        }
        for (Map.Entry<String, String> platform : otherPlatforms.entrySet()) {
            if (loadedPlatforms.contains(platform.getKey())) continue;
            JSONArray details = stationPlatforms(city, platform.getKey(), platform.getValue());
            for (int s = 0; s < details.length(); s++) {
                JSONObject row = details.optJSONObject(s);
                if (row != null && platform.getKey().equals(field(row, "physicalStId"))) addStationRoutes(row, stop, result);
            }
        }
        return new ArrayList<>(result.values());
    }

    private JSONArray stationPlatforms(String city, String platform, String group) throws IOException, JSONException {
        return array(request("stop!encryptedPhyStnDetail.action", city, "physicalStId", platform,
                "namesakeStId", group, "firstLineId", "", "stationId", "",
                "lat", "", "lng", "", "geo_lat", "", "geo_lng", "", "actionState", "1", "permission", "0"), "stationList");
    }

    private static boolean addStationRoutes(JSONObject station, Stop stop, Map<String, StopRoute> result) {
        boolean loaded = false;
        JSONArray lines = array(station, "lines");
        for (int i = 0; i < lines.length(); i++) {
            JSONObject item = lines.optJSONObject(i);
            if (item == null) continue;
            JSONObject rawLine = item.optJSONObject("line");
            Route route = parseRoute(rawLine);
            JSONObject target = item.optJSONObject("targetStation");
            if (route == null || target == null || target.optInt("order") <= 0) continue;
            loaded = true;
            Stop lineStop = new Stop(stop.name, target.optInt("order"), field(target, "sId"), "",
                    target.optDouble("wgsLat"), target.optDouble("wgsLng"), -1);
            String preview = field(rawLine, "shortDesc");
            JSONArray estimates = array(item, "stnStates");
            int bestEta = Integer.MAX_VALUE;
            for (int b = 0; b < estimates.length(); b++) {
                JSONObject bus = estimates.optJSONObject(b);
                int eta = bus == null ? -1 : bus.optInt("travelTime", -1);
                if (eta > 0) bestEta = Math.min(bestEta, eta);
            }
            if (bestEta != Integer.MAX_VALUE) preview = etaText(bestEta);
            String key = route.id + ':' + lineStop.order;
            if (!result.containsKey(key) || !preview.isEmpty()) {
                result.put(key, new StopRoute(lineStop, route, preview));
            }
        }
        return loaded;
    }

    @Override List<Stop> stops(String city, Route route) throws IOException, JSONException {
        JSONObject response = lineDetails(city, route);
        JSONArray rows = array(response, "stations");
        List<Stop> stops = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item == null || item.optInt("order") <= 0 || field(item, "sId").isEmpty()) continue;
            stops.add(new Stop(field(item, "sn"), item.optInt("order"), field(item, "sId"), "",
                    item.optDouble("wgsLat"), item.optDouble("wgsLng"), -1));
        }
        return stops;
    }

    private JSONObject lineDetails(String city, Route route) throws IOException, JSONException {
        return request("line!encryptedLineDetail.action", city, "lineId", route.id,
                "lat", "", "lng", "", "geo_lat", "", "geo_lng", "");
    }

    @Override Timetable timetable(String city, Route route) throws IOException, JSONException {
        JSONObject details = lineDetails(city, route);
        JSONObject line = details.optJSONObject("line");
        String name = line == null ? "" : field(line, "name");
        if (name.isEmpty()) name = route.name.replaceFirst("(?i)^([A-Z]*[0-9]+)路$", "$1");
        try {
            // Omitting tabType keeps the origin departures available for lines using historical reference data.
            JSONObject departures = request("line!preStartTimetableNew.action", city, "lineId", route.id,
                    "lineNo", name, "direction", route.direction);
            return parseTimetable(details, departures);
        } catch (IOException | JSONException e) {
            Timetable hours = parseTimetable(details, null);
            if (hours.windows.isEmpty() && hours.next.isEmpty()) throw e;
            return hours.unavailable();
        }
    }

    static Timetable parseTimetable(JSONObject details, JSONObject response) {
        JSONObject line = details.optJSONObject("line");
        List<OperatingWindow> windows = Collections.emptyList();
        if (line != null) {
            OperatingWindow window = new OperatingWindow(field(line, "firstTime"), field(line, "lastTime"));
            if (!window.isEmpty()) windows = Collections.singletonList(window);
        }
        String next = departureTime(field(details, "preStartTime"));
        List<DepartureGroup> groups = new ArrayList<>();
        Timetable.Kind kind = Timetable.Kind.UNPUBLISHED;
        if (response == null) return new Timetable(windows, groups, next, kind);

        boolean interval = response.optInt("timeTableType") == 2;
        JSONObject block = response.optJSONObject("timetable");
        if (block == null) {
            return new Timetable(windows, groups, next, interval ? Timetable.Kind.INTERVAL : kind);
        }
        String title = field(block, "depTitle");
        boolean historical = title.contains("历史") || (title.isEmpty() && interval);
        if (!historical) {
            String prediction = departureTime(field(block, "nearDepTime"));
            if (!prediction.isEmpty()) next = prediction;
        }
        boolean hasDepartures = false;
        JSONArray lists = array(block, "timetable");
        for (int i = 0; i < lists.length(); i++) {
            JSONObject group = lists.optJSONObject(i);
            if (group == null) continue;
            List<Departure> departures = parseDepartures(group);
            int headway = group.optInt("depInterval", -1);
            if (departures.isEmpty() && headway <= 0) continue;
            OperatingWindow range = new OperatingWindow(field(group, "fTime"), field(group, "eTime"));
            String label = range.first.isEmpty() || range.last.isEmpty()
                    ? range.first + range.last : range.first + " – " + range.last;
            groups.add(new DepartureGroup(label, departures, headway));
            if (!departures.isEmpty()) hasDepartures = true;
        }
        if (hasDepartures) kind = historical ? Timetable.Kind.HISTORICAL : Timetable.Kind.PREDICTED;
        else if (interval || !groups.isEmpty()) kind = Timetable.Kind.INTERVAL;
        return new Timetable(windows, groups, next, kind);
    }

    private static List<Departure> parseDepartures(JSONObject group) {
        List<Departure> departures = new ArrayList<>();
        JSONArray schedules = array(group, "schedules");
        for (int i = 0; i < schedules.length(); i++) {
            JSONObject item = schedules.optJSONObject(i);
            if (item == null) continue;
            String time = departureTime(field(item, "time"));
            if (!time.isEmpty()) departures.add(new Departure(time, "", false));
        }
        if (departures.isEmpty()) {
            JSONArray times = array(group, "times");
            for (int i = 0; i < times.length(); i++) {
                String time = departureTime(times.optString(i).trim());
                if (!time.isEmpty()) departures.add(new Departure(time, "", false));
            }
        }
        return departures;
    }

    @Override Arrival arrival(String city, Route route, Stop stop) throws IOException, JSONException {
        String order = Integer.toString(stop.order);
        boolean coords = Coordinates.valid(stop.lat, stop.lon);
        String lat = coords ? Double.toString(stop.lat) : "";
        String lon = coords ? Double.toString(stop.lon) : "";
        JSONObject response = request("line!encryptedBusDetail.action", city, "cshow", "busDetail",
                "specail", "0", "specialType", "undefined", "lineId", route.id, "targetOrder", order,
                "specialTargetOrder", order, "stationId", stop.id, "lat", lat, "lng", lon,
                "geo_lat", lat, "geo_lng", lon, "userId", "", "h5Id", "", "unionId", "", "accountId", "", "secret", "");
        return parseArrival(response, stop.order);
    }

    private static Route parseRoute(JSONObject row) {
        if (row == null || row.optInt("subwayV2") == 1 || row.optInt("isSubway") == 1) return null;
        String id = field(row, "lineId"), name = field(row, "name");
        if (id.isEmpty() || name.isEmpty()) return null;
        if (name.matches("(?i)[A-Z]*[0-9]+")) name += "路";
        return new Route(name, field(row, "direction"), field(row, "startSn"), field(row, "endSn"), id);
    }

    static Arrival parseArrival(JSONObject response, int targetOrder) {
        if (!response.optBoolean("realData", true)) return new Arrival("未开通实时查询", "");
        JSONArray buses = array(response, "buses");
        List<Vehicle> vehicles = new ArrayList<>();
        List<int[]> predictions = new ArrayList<>();
        int nearestOrder = -1;
        for (int i = 0; i < buses.length(); i++) {
            JSONObject bus = buses.optJSONObject(i);
            if (bus == null) continue;
            int order = bus.optInt("order", -1);
            double lat = bus.optDouble("lat"), lon = bus.optDouble("lng");
            if (order <= 0 && !Coordinates.valid(lat, lon)) continue;
            String id = field(bus, "licence");
            if (id.isEmpty() || id.equals(field(bus, "busId"))) id = "";
            vehicles.add(new Vehicle(id, "", order, lat, lon, bus.optInt("state", -1) == 1));
            if (order > targetOrder) continue;
            nearestOrder = Math.max(nearestOrder, order);
            int eta = travelTime(bus, targetOrder);
            if (eta > 0) predictions.add(new int[]{eta, Math.max(0, targetOrder - order), bus.optInt("distanceToWaitStn", -1)});
        }
        if (!predictions.isEmpty()) {
            Collections.sort(predictions, (a, b) -> Integer.compare(a[0], b[0]));
            int[] best = predictions.get(0);
            String distance = best[2] > 0 ? best[2] + " 米" : "";
            String detail = combine(best[1] > 0 ? "还有 " + best[1] + " 站" : "", distance);
            if (predictions.size() > 1) {
                detail += (detail.isEmpty() ? "" : "\n") + "下一班 " + etaText(predictions.get(1)[0]);
            }
            return new Arrival(etaText(best[0]), detail, best[0], ArrivalRules.isEtaImminent(best[0]), vehicles);
        }
        if (nearestOrder > 0) {
            int away = targetOrder - nearestOrder;
            return new Arrival(away == 0 ? "车辆接近本站" : "还有 " + away + " 站", "暂无到站时间预测", -1, false, vehicles);
        }
        String departure = field(response, "preStartTime");
        JSONObject line = response.optJSONObject("line");
        String status = line == null ? "" : field(line, "shortDesc");
        return new Arrival(status.isEmpty() ? (vehicles.isEmpty() ? "暂无实时车辆" : "车辆已过本站") : status,
                departure.isEmpty() ? "" : "起点预计 " + departure + " 发车", -1, false, vehicles);
    }

    private static int travelTime(JSONObject bus, int stopOrder) {
        JSONArray travels = array(bus, "travels");
        for (int i = 0; i < travels.length(); i++) {
            JSONObject estimate = travels.optJSONObject(i);
            if (estimate != null && estimate.optInt("order") == stopOrder) return estimate.optInt("travelTime", -1);
        }
        return -1;
    }

    private static String etaText(int seconds) {
        return ArrivalRules.isEtaImminent(seconds) ? "即将到站" : ArrivalRules.minutesText(seconds);
    }

    private JSONObject request(String path, String city, String... fields) throws IOException, JSONException {
        String cityId = cities.get(city);
        if (cityId == null) throw new IOException("车来了未收录该城市");
        Map<String, String> params = new LinkedHashMap<>();
        putPairs(params, DEFAULTS);
        params.put("cityId", cityId);
        params.put("localCityId", cityId);
        putPairs(params, fields);
        try {
            StringBuilder query = new StringBuilder(), quoted = new StringBuilder();
            for (Map.Entry<String, String> param : params.entrySet()) {
                if (query.length() != 0) {
                    query.append('&');
                    quoted.append('&');
                }
                query.append(param.getKey()).append('=').append(URLEncoder.encode(param.getValue(), "UTF-8"));
                quoted.append('"').append(param.getKey()).append("\"=\"").append(param.getValue()).append('"');
            }
            byte[] digest = MessageDigest.getInstance("MD5").digest((quoted + "qwihrnbtmj").getBytes(StandardCharsets.UTF_8));
            query.append("&cryptoSign=");
            for (byte b : digest) query.append(Character.forDigit((b & 0xff) >> 4, 16)).append(Character.forDigit(b & 15, 16));
            HttpURLConnection connection = (HttpURLConnection) new URL(BASE_URL + path + '?' + query).openConnection();
            try {
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(9000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Referer", "https://servicewechat.com/wx71d589ea01ce3321/814/page-frame.html");
                connection.setRequestProperty("xweb_xhr", "1");
                connection.setRequestProperty("Content-Type", "text");
                connection.setRequestProperty("Sec-Fetch-Site", "cross-site");
                connection.setRequestProperty("Sec-Fetch-Mode", "cors");
                connection.setRequestProperty("Sec-Fetch-Dest", "empty");
                connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
                String body = read(connection);
                int start = body.indexOf('{'), end = body.lastIndexOf('}');
                if (start < 0 || end < start) throw new IOException("车来了响应格式错误");
                JSONObject envelope = new JSONObject(body.substring(start, end + 1)).getJSONObject("jsonr");
                JSONObject data = envelope.optJSONObject("data");
                if (data == null) throw new IOException("车来了未返回数据（" + field(envelope, "status") + "）");
                String encrypted = field(data, "encryptResult");
                if (encrypted.isEmpty()) return data;
                Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
                SecretKeySpec key = new SecretKeySpec("FF32AE65FBFD19414EAAFF6291A54B42".getBytes(StandardCharsets.UTF_8), "AES");
                cipher.init(Cipher.DECRYPT_MODE, key);
                return new JSONObject(new String(cipher.doFinal(decoder.decode(encrypted)), StandardCharsets.UTF_8));
            } finally {
                connection.disconnect();
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("车来了响应无法解析", e);
        }
    }

    private static void putPairs(Map<String, String> params, String[] pairs) {
        for (int i = 0; i < pairs.length; i += 2) params.put(pairs[i], pairs[i + 1]);
    }
}
