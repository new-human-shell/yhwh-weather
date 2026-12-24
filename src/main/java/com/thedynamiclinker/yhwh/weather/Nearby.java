package com.thedynamiclinker.yhwh.weather;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One foreground, approximate fix. The activity owns permission requests and calls cancel on stop. */
final class Nearby {
    private static final long FRESH = TimeUnit.MINUTES.toNanos(2);
    private static final long MAX_AGE = TimeUnit.MINUTES.toNanos(30);
    private static final ExecutorService LABELS = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final LocationManager manager;
    private Lookup current;

    Nearby(Context context) {
        app = context.getApplicationContext();
        manager = app.getSystemService(LocationManager.class);
    }

    void start(Consumer<Weather.Place> result) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> start(result));
            return;
        }
        cancel();
        current = new Lookup(result);
        current.begin();
    }

    void cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::cancel);
            return;
        }
        Lookup old = current;
        current = null;
        if (old == null) return;
        old.callback = null;
        old.stopListening();
        main.removeCallbacks(old.labelTimeout);
        if (old.labelWork != null) old.labelWork.cancel(true);
    }

    private boolean permitted() {
        try {
            return manager != null && app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                && (Build.VERSION.SDK_INT >= 28 ? manager.isLocationEnabled()
                        : manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    // Only retain or pass the rounded coordinates to the geocoder and weather request.
    static Weather.Place approximate(double lat, double lon, float accuracy, long ageNanos) {
        if (!Double.isFinite(lat) || Math.abs(lat) > 90 || !Double.isFinite(lon) || Math.abs(lon) > 180
                || !(accuracy > 0 && accuracy <= 20_000) || ageNanos < 0 || ageNanos > MAX_AGE) {
            return null;
        }
        return new Weather.Place("Current location", "", "",
                Math.round(lat * 100) / 100.0, Math.round(lon * 100) / 100.0);
    }

    private final class Lookup implements LocationListener {
        private Consumer<Weather.Place> callback;
        private final List<CancellationSignal> signals = new ArrayList<>();
        private final Runnable fixTimeout = this::select;
        private final Runnable labelTimeout = () -> finish(this.best);
        private Weather.Place best;
        private long timestamp;
        private int pending;
        private boolean legacy, selected;
        private Future<?> labelWork;

        Lookup(Consumer<Weather.Place> result) { callback = result; }

        private void consider(Location location) {
            if (location == null || !location.hasAccuracy()) return;
            long time = location.getElapsedRealtimeNanos();
            if (time <= timestamp) return;
            Weather.Place place = approximate(location.getLatitude(), location.getLongitude(),
                    location.getAccuracy(), SystemClock.elapsedRealtimeNanos() - time);
            if (place != null) {
                timestamp = time;
                best = place;
            }
        }

        private boolean fresh() {
            return best != null && SystemClock.elapsedRealtimeNanos() - timestamp <= FRESH;
        }

        @SuppressWarnings("MissingPermission")
        void begin() {
            if (!permitted()) { finish(null); return; }
            List<String> providers = new ArrayList<>();
            providers.add(LocationManager.NETWORK_PROVIDER);
            if (Build.VERSION.SDK_INT >= 31) providers.add(LocationManager.FUSED_PROVIDER);
            providers.add(LocationManager.PASSIVE_PROVIDER);
            List<String> enabled = new ArrayList<>();
            for (String provider : providers) {
                try {
                    if (!manager.isProviderEnabled(provider)) continue;
                    if (!LocationManager.PASSIVE_PROVIDER.equals(provider)) enabled.add(provider);
                    consider(manager.getLastKnownLocation(provider));
                } catch (RuntimeException unavailable) {
                    // An optional provider may be missing or require a different permission.
                }
            }
            if (fresh() || enabled.isEmpty()) { select(); return; }
            main.postDelayed(fixTimeout, 8_000);
            for (String provider : enabled) request(provider);
            if (pending == 0) select();
        }

        @SuppressWarnings({"MissingPermission", "deprecation"})
        private void request(String provider) {
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    CancellationSignal signal = new CancellationSignal();
                    signals.add(signal);
                    manager.getCurrentLocation(provider, signal, main::post, this::onLocationChanged);
                } else {
                    legacy = true;
                    manager.requestSingleUpdate(provider, this, Looper.getMainLooper());
                }
                pending++;
            } catch (RuntimeException unavailable) {
                // Other providers or a recent cached fix may still be usable.
            }
        }

        @Override public void onLocationChanged(Location location) {
            if (current != this || selected) return;
            consider(location);
            if (--pending == 0 || fresh()) select();
        }

        @Override public void onProviderDisabled(String provider) { onLocationChanged((Location) null); }
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

        void stopListening() {
            main.removeCallbacks(fixTimeout);
            if (legacy) {
                try { manager.removeUpdates(this); } catch (RuntimeException ignored) {}
                legacy = false;
            }
            for (CancellationSignal signal : signals) {
                try { signal.cancel(); } catch (RuntimeException ignored) {}
            }
            signals.clear();
        }

        private void select() {
            if (current != this || selected) return;
            selected = true;
            stopListening();
            if (best == null || !permitted() || SystemClock.elapsedRealtimeNanos() - timestamp > MAX_AGE) {
                finish(null);
                return;
            }
            main.postDelayed(labelTimeout, 1_500);
            labelWork = LABELS.submit(() -> {
                Weather.Place place = city(app, best);
                if (!Thread.currentThread().isInterrupted()) main.post(() -> finish(place));
            });
        }

        private void finish(Weather.Place place) {
            if (current != this) return;
            Consumer<Weather.Place> result = callback;
            cancel();
            result.accept(place != null && permitted() ? place : null);
        }
    }

    private static String clean(String text) { return text == null ? "" : text.trim(); }

    // The synchronous Geocoder API runs only on the worker and never holds up the forecast.
    @SuppressWarnings("deprecation")
    private static Weather.Place city(Context app, Weather.Place place) {
        try {
            if (!Geocoder.isPresent()) return place;
            List<Address> found = new Geocoder(app).getFromLocation(place.latitude(), place.longitude(), 1);
            if (found == null || found.isEmpty()) return place;
            Address address = found.get(0);
            String city = clean(address.getLocality());
            if (city.isEmpty()) city = clean(address.getSubAdminArea());
            if (!city.isEmpty()) return new Weather.Place(city, clean(address.getAdminArea()),
                    clean(address.getCountryName()), place.latitude(), place.longitude());
        } catch (IOException | RuntimeException unavailable) {
            // An approximate fix is still useful without a city label.
        }
        return place;
    }
}
