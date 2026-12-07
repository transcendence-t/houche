package com.commute.busboard;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import com.commute.busboard.TransitSource.Route;
import com.commute.busboard.TransitSource.Stop;

import org.json.JSONException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class TransitSources {
    private static final String NANPING_MYGOLBS = "南平市";

    enum Provider {
        MYGOLBS("南平市", "cities.txt"),
        CHELAILE("南平", "chelaile-cities.tsv");

        final String defaultCity, asset;

        Provider(String defaultCity, String asset) {
            this.defaultCity = defaultCity;
            this.asset = asset;
        }

        static Provider saved(String value) {
            for (Provider source : values()) if (source.name().equals(value)) return source;
            return MYGOLBS;
        }
    }

    private final Context context;
    private final MyGolbs mygolbs = new MyGolbs();
    private Map<String, String> chelaileCities;
    private Chelaile chelaile;

    TransitSources(Context context) {
        this.context = context.getApplicationContext();
    }

    synchronized TransitSource get(Provider provider) {
        if (provider == Provider.MYGOLBS) return mygolbs;
        if (chelaile == null) {
            chelaile = new Chelaile(chelaileCities(), value -> Base64.decode(value, Base64.DEFAULT));
        }
        return chelaile;
    }

    static final class Match<T> {
        final Provider source;
        final String city;
        final T value;

        Match(Provider source, String city, T value) {
            this.source = source;
            this.city = city;
            this.value = value;
        }
    }

    List<Match<Route>> searchRoutes(Provider provider, String city, String keyword) throws IOException, JSONException {
        String key = TransitSource.searchKey(keyword);
        boolean localDistrict = city.equals("南平") || city.equals(NANPING_MYGOLBS);
        String districtLine = localDistrict ? key.replaceFirst("^建阳区?\\s*(?=[A-Z0-9])", "") : key;
        if (!key.equals(districtLine)) {
            List<Match<Route>> matches = new ArrayList<>();
            for (Route route : mygolbs.routes(NANPING_MYGOLBS, districtLine)) {
                if (jianyang(route.name)) matches.add(new Match<>(Provider.MYGOLBS, NANPING_MYGOLBS, route));
            }
            return matches;
        }
        List<Match<Route>> matches = matches(provider, city, get(provider).routes(city, keyword));
        if (!supplementNanping(provider, city)) return matches;
        try {
            boolean noPrimary = matches.isEmpty();
            for (Route route : mygolbs.routes(NANPING_MYGOLBS, keyword)) {
                if (noPrimary || jianyang(route.name)) matches.add(new Match<>(Provider.MYGOLBS, NANPING_MYGOLBS, route));
            }
        } catch (IOException | JSONException e) {
            if (matches.isEmpty()) throw e;
            Log.w("BusBoard", "Nanping supplementary route search failed", e);
        }
        return matches;
    }

    List<Match<Stop>> searchStops(Provider provider, String city, String keyword) throws IOException, JSONException {
        List<Match<Stop>> matches = matches(provider, city, get(provider).searchStops(city, keyword));
        if (!supplementNanping(provider, city)) return matches;
        try {
            boolean noPrimary = matches.isEmpty();
            for (Stop stop : mygolbs.searchStops(NANPING_MYGOLBS, keyword)) {
                if (noPrimary || jianyang(stop.name)) matches.add(new Match<>(Provider.MYGOLBS, NANPING_MYGOLBS, stop));
            }
        } catch (IOException | JSONException e) {
            if (matches.isEmpty()) throw e;
            Log.w("BusBoard", "Nanping supplementary stop search failed", e);
        }
        return matches;
    }

    List<Match<Stop>> nearby(Provider provider, String city, double lat, double lon) throws IOException, JSONException {
        List<Stop> local = get(provider).nearby(city, lat, lon);
        if (local.isEmpty() && supplementNanping(provider, city)) {
            return matches(Provider.MYGOLBS, NANPING_MYGOLBS, mygolbs.nearby(NANPING_MYGOLBS, lat, lon));
        }
        return matches(provider, city, local);
    }

    private static boolean supplementNanping(Provider provider, String city) {
        return provider == Provider.CHELAILE && city.equals("南平");
    }

    private static boolean jianyang(String value) {
        return value.contains("建阳") || value.contains("武夷新区");
    }

    private static <T> List<Match<T>> matches(Provider provider, String city, List<T> items) {
        List<Match<T>> matches = new ArrayList<>();
        for (T item : items) matches.add(new Match<>(provider, city, item));
        return matches;
    }

    synchronized List<String> cities(Provider provider) {
        return new ArrayList<>((provider == Provider.MYGOLBS ? readCities(provider) : chelaileCities()).keySet());
    }

    private Map<String, String> chelaileCities() {
        if (chelaileCities == null) chelaileCities = readCities(Provider.CHELAILE);
        return chelaileCities;
    }

    private Map<String, String> readCities(Provider provider) {
        Map<String, String> cities = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open(provider.asset), StandardCharsets.UTF_8))) {
            String row;
            while ((row = reader.readLine()) != null) {
                String[] fields = row.split("\t", 2);
                cities.put(fields[0], fields.length == 2 ? fields[1] : fields[0]);
            }
        } catch (IOException e) {
            Log.e("BusBoard", "Cannot read city list for " + provider.name(), e);
        }
        return cities;
    }
}
