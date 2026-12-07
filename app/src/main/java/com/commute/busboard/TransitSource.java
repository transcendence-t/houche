package com.commute.busboard;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

abstract class TransitSource {
    abstract List<Route> routes(String city, String keyword) throws IOException, JSONException;
    abstract List<Stop> searchStops(String city, String keyword) throws IOException, JSONException;
    abstract List<Stop> nearby(String city, double lat, double lon) throws IOException, JSONException;
    abstract List<StopRoute> stopRoutes(String city, Stop stop) throws IOException, JSONException;
    abstract List<Stop> stops(String city, Route route) throws IOException, JSONException;
    abstract Arrival arrival(String city, Route route, Stop stop) throws IOException, JSONException;

    static String searchKey(String keyword) {
        return Normalizer.normalize(keyword, Normalizer.Form.NFKC).trim().toUpperCase(Locale.ROOT);
    }

    static final class Route {
        final String name, direction, from, to, id;

        Route(String name, String direction, String from, String to) {
            this(name, direction, from, to, name + ":" + direction);
        }

        Route(String name, String direction, String from, String to, String id) {
            this.name = name;
            this.direction = direction;
            this.from = from;
            this.to = to;
            this.id = id;
        }

        String heading() {
            return to.isEmpty() ? "方向 " + direction : "开往 " + to;
        }
    }

    static final class Stop {
        final String name, id, groupId;
        final int order, meters;
        final double lat, lon;

        Stop(String name, int order) {
            this(name, order, "", "", Double.NaN, Double.NaN, -1);
        }

        Stop(String name, int order, String id, String groupId, double lat, double lon, int meters) {
            this.name = name;
            this.order = order;
            this.id = id;
            this.groupId = groupId;
            this.lat = lat;
            this.lon = lon;
            this.meters = meters;
        }
    }

    static final class StopRoute {
        final Stop stop;
        final Route route;
        final String preview;

        StopRoute(Stop stop, Route route, String preview) {
            this.stop = stop;
            this.route = route;
            this.preview = preview;
        }
    }

    static final class Vehicle {
        final String id, stopName;
        // The stop the bus is driving toward, or the stop it is already serving when arrived is true.
        final int order;
        final double lat, lon;
        final boolean arrived;

        Vehicle(String id, String stopName, int order, double lat, double lon, boolean arrived) {
            this.id = id;
            this.stopName = stopName;
            this.order = order;
            this.lat = lat;
            this.lon = lon;
            this.arrived = arrived;
        }
    }

    static final class Arrival {
        final String headline, detail;
        final int seconds;
        final boolean approaching;
        final List<Vehicle> vehicles;

        Arrival(String headline, String detail) {
            this(headline, detail, -1, false, Collections.emptyList());
        }

        Arrival(String headline, String detail, int seconds, boolean approaching, List<Vehicle> vehicles) {
            this.headline = headline;
            this.detail = detail;
            this.seconds = seconds;
            this.approaching = approaching;
            this.vehicles = vehicles;
        }

        boolean shouldNotify() {
            return approaching || (seconds > 0 && seconds <= 120);
        }
    }

    // Adapted from Trackr ArrivalRules.kt and ArrivalText.kt (MIT, see licenses/Trackr.txt).
    static final class ArrivalRules {
        static boolean isEtaImminent(int seconds) {
            return seconds >= 1 && seconds <= 45;
        }

        static String minutesText(int seconds) {
            return seconds > 0 ? Math.max(1, Math.round(seconds / 60f)) + " 分钟" : "";
        }
    }

    static String field(JSONObject object, String name) {
        return object.isNull(name) ? "" : object.optString(name).trim();
    }

    static JSONArray array(JSONObject object, String name) {
        JSONArray list = object.optJSONArray(name);
        return list == null ? new JSONArray() : list;
    }

    static String combine(String first, String second) {
        if (first.isEmpty()) return second;
        return second.isEmpty() ? first : first + " · " + second;
    }

    static String read(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + status);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                connection.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder response = new StringBuilder();
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) response.append(buffer, 0, count);
            return response.toString();
        }
    }
}
