package com.thedynamiclinker.yhwh.weather;

import android.content.Context;

import app.optagent.SettingsAdapter;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class WeatherLocationProfileTest {
    @Test public void modesPersistAndRemovingOverridePreservesManualPlace() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String place = "{\"name\":\"PrivateFixture\",\"latitude\":41.12345,\"longitude\":-73.12345}";
        var city = context.getSharedPreferences("city", Context.MODE_PRIVATE);
        assertTrue(city.edit().putString("place", place).commit());

        // Legacy profiles have no override. Only the native activity chooses a default.
        assertTrue(SettingsAdapter.apply(context, "{\"hours\":12}"));
        assertFalse(WeatherProfile.active(context).has("locationMode"));
        for (String mode : new String[]{"auto", "manual"}) {
            String raw = new JSONObject().put("locationMode", mode).put("hours", 12).toString();
            assertTrue(SettingsAdapter.apply(context, raw));
            assertEquals(mode, WeatherProfile.active(context).getString("locationMode"));
            assertEquals(12, WeatherProfile.active(context).getInt("hours"));
            assertEquals(place, city.getString("place", null));
            String metrics = SettingsAdapter.read(context);
            assertEquals(0, new JSONObject(metrics).getInt("ready"));
            for (String hidden : new String[]{"PrivateFixture", "latitude", "longitude",
                    "41.12345", "-73.12345", "locationMode", "permission"}) {
                assertFalse(metrics.contains(hidden));
            }
        }
        assertTrue(SettingsAdapter.apply(context, "{}"));
        assertFalse(WeatherProfile.active(context).has("locationMode"));
        assertEquals(place, city.getString("place", null));
    }

    @Test public void invalidProvidersCoordinatesAndPermissionsAreRejectedAtomically() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        assertTrue(SettingsAdapter.apply(context, "{\"locationMode\":\"manual\",\"hours\":6}"));
        for (String bad : new String[]{
                "{\"locationMode\":\"AUTO\"}", "{\"locationMode\":\"gps\"}",
                "{\"locationMode\":\"ip\"}", "{\"locationMode\":true}", "{\"locationMode\":null}",
                "{\"locationMode\":[\"auto\"]}", "{\"locationMode\":{\"provider\":\"wifi\"}}",
                "{\"locationMode\":\"auto\",\"latitude\":0,\"longitude\":0}",
                "{\"locationMode\":\"auto\",\"permission\":true}",
                "{\"locationMode\":\"auto\",\"backgroundLocation\":true}"}) {
            assertFalse(bad, SettingsAdapter.apply(context, bad));
            JSONObject current = WeatherProfile.active(context);
            assertEquals("manual", current.getString("locationMode"));
            assertEquals(6, current.getInt("hours"));
        }
    }
}
