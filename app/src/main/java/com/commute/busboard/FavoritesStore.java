package com.commute.busboard;

import android.content.SharedPreferences;
import android.util.Log;

import com.commute.busboard.TransitSource.Arrival;
import com.commute.busboard.TransitSource.Route;
import com.commute.busboard.TransitSource.Stop;
import com.commute.busboard.TransitSources.Provider;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class FavoritesStore {
    static final class Favorite {
        final String city;
        final Provider source;
        final Route route;
        final Stop stop;
        Arrival snapshot;
        long updatedAt;

        Favorite(Provider source, String city, Route route, Stop stop) {
            this.source = source;
            this.city = city;
            this.route = route;
            this.stop = stop;
        }

        String key() {
            return source.name() + '\n' + city + '\n' + route.id + '\n' + stop.order;
        }

        static Favorite fromJson(JSONObject row) throws JSONException {
            String name = row.getString("name"), direction = row.getString("direction");
            Route route = new Route(name, direction, row.optString("from"), row.getString("to"),
                    row.optString("routeId", name + ":" + direction));
            Stop stop = new Stop(row.getString("stop"), row.getInt("order"), row.optString("stopId"), "",
                    row.optDouble("lat"), row.optDouble("lon"), -1);
            Favorite favorite = new Favorite(Provider.saved(row.optString("source")), row.getString("city"), route, stop);
            favorite.updatedAt = row.optLong("updatedAt");
            if (favorite.updatedAt > 0) favorite.snapshot = new Arrival(row.getString("headline"), row.optString("detail"));
            return favorite;
        }

        JSONObject toJson() throws JSONException {
            JSONObject row = new JSONObject().put("source", source.name()).put("city", city)
                    .put("name", route.name).put("direction", route.direction).put("routeId", route.id)
                    .put("from", route.from).put("to", route.to).put("stop", stop.name)
                    .put("order", stop.order).put("stopId", stop.id);
            if (Coordinates.valid(stop.lat, stop.lon)) row.put("lat", stop.lat).put("lon", stop.lon);
            if (snapshot != null) row.put("headline", snapshot.headline).put("detail", snapshot.detail).put("updatedAt", updatedAt);
            return row;
        }
    }

    private final SharedPreferences prefs;

    FavoritesStore(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    Provider source() {
        return Provider.saved(prefs.getString("source", ""));
    }

    String city(Provider provider) {
        String city = prefs.getString(cityKey(provider), "");
        return city.isEmpty() ? provider.defaultCity : city;
    }

    void saveCity(Provider provider, String city) {
        prefs.edit().putString(cityKey(provider), city).apply();
    }

    private String cityKey(Provider provider) {
        return provider == Provider.MYGOLBS ? "city" : "city_" + provider.name();
    }

    Favorite widgetFavorite() {
        String pinned = prefs.getString("widget_favorite", "");
        List<Favorite> items = load();
        for (Favorite item : items) if (item.key().equals(pinned)) return item;
        return items.isEmpty() ? null : items.get(0);
    }

    void setWidgetFavorite(Favorite favorite) {
        prefs.edit().putString("widget_favorite", favorite.key()).apply();
    }

    List<Favorite> load() {
        List<Favorite> items = new ArrayList<>();
        try {
            JSONArray rows = new JSONArray(prefs.getString("favorites", "[]"));
            for (int i = 0; i < rows.length(); i++) {
                items.add(Favorite.fromJson(rows.getJSONObject(i)));
            }
        } catch (JSONException e) {
            Log.e("FavoritesStore", "Invalid saved favorites", e);
        }
        return items;
    }

    void save(List<Favorite> items) {
        JSONArray rows = new JSONArray();
        try {
            for (Favorite favorite : items) rows.put(favorite.toJson());
        } catch (JSONException e) {
            throw new IllegalStateException("Could not serialize favorites", e);
        }
        prefs.edit().putString("favorites", rows.toString()).apply();
    }
}
