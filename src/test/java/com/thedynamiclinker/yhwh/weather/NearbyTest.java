package com.thedynamiclinker.yhwh.weather;

import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class NearbyTest {
    @Test public void roundsBeforeReturningAnUnnamedPlace() {
        Weather.Place place = Nearby.approximate(37.778934, -122.416878, 1800, 0);
        assertEquals("Current location", place.city());
        assertEquals("", place.detail());
        assertEquals(37.78, place.latitude(), 0.000001);
        assertEquals(-122.42, place.longitude(), 0.000001);
    }

    @Test public void rejectsExpiredAndFutureFixes() {
        long expiry = TimeUnit.MINUTES.toNanos(30);
        assertEquals(0.0, Nearby.approximate(0, 0, 500, expiry).latitude(), 0);
        assertNull(Nearby.approximate(0, 0, 500, expiry + 1));
        assertNull(Nearby.approximate(0, 0, 500, -1));
    }

    @Test public void rejectsInvalidCoordinatesAndUnusableAccuracy() {
        for (double lat : new double[]{-91, 91, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertNull(Nearby.approximate(lat, 0, 100, 0));
        }
        for (double lon : new double[]{-181, 181, Double.NaN, Double.NEGATIVE_INFINITY}) {
            assertNull(Nearby.approximate(0, lon, 100, 0));
        }
        for (float accuracy : new float[]{-1, 0, Float.NaN, Float.POSITIVE_INFINITY, 20_001}) {
            assertNull(Nearby.approximate(0, 0, accuracy, 0));
        }
    }
}
