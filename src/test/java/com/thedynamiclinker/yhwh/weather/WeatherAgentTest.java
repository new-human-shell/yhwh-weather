package com.thedynamiclinker.yhwh.weather;

import static org.junit.Assert.*;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import app.optagent.SettingsAdapter;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w412dp-h915dp-xxhdpi")
public class WeatherAgentTest {
    private static final String FORECAST="""
        {"current":{"time":"2026-06-12T09:00","temperature_2m":20,"apparent_temperature":19,
          "relative_humidity_2m":56,"weather_code":2,"wind_speed_10m":18},
         "hourly":{"time":["2026-06-12T10:00","2026-06-12T11:00"],"temperature_2m":[20,22],
          "weather_code":[1,2],"precipitation_probability":[5,72]},
         "daily":{"time":["2026-06-12","2026-06-13"],"temperature_2m_min":[9,11],
          "temperature_2m_max":[25,26],"precipitation_probability_max":[75,84],"weather_code":[1,2]}}
        """;

    private static void cache(Context c) {
        c.getSharedPreferences("city",0).edit()
            .putString("place","{\"name\":\"Local Only\",\"latitude\":23.123456,\"longitude\":11.87654}")
            .putString("forecast",FORECAST).putLong("updated_at",System.currentTimeMillis())
            .putBoolean("fahrenheit",true).commit();
    }

    private static void labels(View v,List<String> out) {
        if (v instanceof TextView t) out.add(t.getText().toString());
        if (v instanceof ViewGroup group)
            for (int i=0;i<group.getChildCount();i++) labels(group.getChildAt(i),out);
    }

    private static List<String> screen(WeatherActivity activity) {
        List<String> words=new ArrayList<>();
        labels(activity.findViewById(android.R.id.content),words);
        return words;
    }

    @Test public void forecastChangesApplyAndReverseAcrossRecreation() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        cache(c);
        String profile="""
            {"units":"C","clock":"24h","title":"Sky desk","hourTitle":"Coming up","dayTitle":"This week",
             "order":["daily","current","hourly"],"dashboard":["rain","wind","high","low"],
             "windUnits":"m/s","hours":1,"showNote":false,"radius":14,"panel":"#222244",
             "alerts":[{"metric":"nextRain","op":">=","value":40,"text":"Pack an umbrella"}],
             "ui":[{"target":"agent","when":"connected","title":"Sky lab","subtitle":"Talk","size":24,"subtitleSize":12},
                   {"target":"agent","when":"disconnected","title":"Sign in","subtitle":"Connect ChatGPT"}]}
            """;
        var lifecycle=Robolectric.buildActivity(WeatherActivity.class).setup();
        assertTrue(screen(lifecycle.get()).contains("°F"));
        lifecycle.pause();
        assertTrue(SettingsAdapter.apply(c,profile));
        lifecycle.resume();
        List<String> names=screen(lifecycle.get());
        assertTrue(names.toString(),names.containsAll(List.of("Sky desk","Pack an umbrella","°C","20°","5 m/s",
            "This week","Coming up","Sign in\nConnect ChatGPT","10:00")));
        assertFalse(names.contains("11:00"));
        assertTrue(names.indexOf("This week")<names.indexOf("20°"));
        assertEquals("Sky lab",WeatherProfile.agent(WeatherProfile.active(c),true).getString("title"));
        String metrics=SettingsAdapter.read(c);
        assertFalse(metrics.contains("Local Only") || metrics.contains("latitude") || metrics.contains("23.123456"));
        assertEquals(72,new JSONObject(metrics).getInt("nextRain"));
        assertEquals(68,new JSONObject(metrics).getInt("tempF"));
        lifecycle.recreate();
        assertTrue(screen(lifecycle.get()).contains("Sky desk"));
        assertTrue(SettingsAdapter.apply(c,"{}"));
        lifecycle.recreate();
        names=screen(lifecycle.get());
        assertTrue(names.contains("°F"));
        assertFalse(names.contains("Pack an umbrella"));
        assertTrue(names.contains("Local Only"));
        lifecycle.pause().stop().destroy();
    }

    @Test public void modelReplyChangesTheNativeScreen() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        cache(c);
        JSONObject payload=new JSONObject(FORECAST);
        JSONObject days=payload.getJSONObject("daily");
        for (int day=14; day<=18; day++) {
            days.getJSONArray("time").put("2026-06-"+day);
            days.getJSONArray("temperature_2m_min").put(10);
            days.getJSONArray("temperature_2m_max").put(22);
            days.getJSONArray("precipitation_probability_max").put(5);
            days.getJSONArray("weather_code").put(2);
        }
        c.getSharedPreferences("city",0).edit().putString("forecast",payload.toString()).commit();
        // Actual generated response to a five-day dashboard and connected-button request.
        String model="""
            {"title":"Five-day weather at a glance","place":"home","options":{"showCurrent":true,"showNote":false,"showMetrics":true,"dashboard":["wind","rain"],"showHourly":false,"showDaily":true,"days":5,"ui":[{"target":"agent","when":"connected","title":"Sky watch","subtitle":"Forecast lab"}]},"blocks":[]}
            """;
        assertTrue(SettingsAdapter.apply(c,new JSONObject(model).getJSONObject("options").toString()));
        var lifecycle=Robolectric.buildActivity(WeatherActivity.class).setup();
        List<String> names=screen(lifecycle.get());
        assertTrue(names.toString(),names.containsAll(List.of("Wind","Rain","75%","68°","5 days")));
        assertFalse(names.contains("Humidity"));
        assertFalse(names.contains("Feels like"));
        assertFalse(names.contains("Next 2 hours"));
        JSONObject agent=WeatherProfile.agent(WeatherProfile.active(c),true);
        assertEquals("Sky watch",agent.getString("title"));
        assertEquals("Forecast lab",agent.getString("subtitle"));
        assertFalse(WeatherProfile.agent(WeatherProfile.active(c),false).has("subtitle"));
        lifecycle.pause().stop().destroy();
    }

    @Test public void invalidOverridesAreAtomic() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        assertTrue(SettingsAdapter.apply(c,"{\"days\":3,\"hours\":24}"));
        for (String bad:List.of("{\"days\":8}","{\"hours\":1.5}","{\"location\":true}",
            "{\"dashboard\":[\"high\",\"high\"]}","{\"alerts\":[{\"metric\":\"url\"}]}",
            "{\"ui\":[{\"target\":\"agent\",\"onclick\":\"open\"}]}",
            "{\"showCurrent\":false,\"showHourly\":false,\"showDaily\":false}")) {
            assertFalse(SettingsAdapter.apply(c,bad));
            assertEquals(3,WeatherProfile.active(c).getInt("days"));
        }
        assertEquals(0,new JSONObject(SettingsAdapter.read(c)).getInt("ready"));
    }
}
