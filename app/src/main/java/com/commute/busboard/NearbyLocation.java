package com.commute.busboard;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class NearbyLocation implements LocationListener {
    interface Callback { void accept(Location location); }

    private final Context context;
    private final LocationManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish(null);
    private Callback callback;

    NearbyLocation(Context context) {
        this.context = context;
        manager = context.getSystemService(LocationManager.class);
    }

    static boolean allowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    void locate(Callback result) {
        cancel();
        callback = result;
        List<String> enabled = manager.getProviders(true);
        List<String> providers = new ArrayList<>(3);
        if (Build.VERSION.SDK_INT >= 31 && enabled.contains(LocationManager.FUSED_PROVIDER)) providers.add(LocationManager.FUSED_PROVIDER);
        if (enabled.contains(LocationManager.NETWORK_PROVIDER)) providers.add(LocationManager.NETWORK_PROVIDER);
        if (enabled.contains(LocationManager.GPS_PROVIDER)
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            providers.add(LocationManager.GPS_PROVIDER);
        }
        Location latest = null;
        for (String provider : providers) {
            Location recent = manager.getLastKnownLocation(provider);
            if (recent != null && Coordinates.valid(recent.getLatitude(), recent.getLongitude())
                    && SystemClock.elapsedRealtimeNanos() - recent.getElapsedRealtimeNanos()
                    < TimeUnit.SECONDS.toNanos(20) && (latest == null || recent.getAccuracy() < latest.getAccuracy())) latest = recent;
        }
        if (latest != null || providers.isEmpty()) {
            finish(latest);
            return;
        }
        for (String provider : providers) manager.requestLocationUpdates(provider, 500, 0, this, Looper.getMainLooper());
        main.postDelayed(timeout, 15_000L);
    }

    void cancel() {
        main.removeCallbacks(timeout);
        if (callback != null) manager.removeUpdates(this);
        callback = null;
    }

    private void finish(Location location) {
        Callback result = callback;
        cancel();
        if (result != null) result.accept(location);
    }

    @Override public void onLocationChanged(Location location) {
        if (Coordinates.valid(location.getLatitude(), location.getLongitude())) finish(location);
    }
    @Override public void onProviderEnabled(String provider) { }
    @Override public void onProviderDisabled(String provider) { }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
}
