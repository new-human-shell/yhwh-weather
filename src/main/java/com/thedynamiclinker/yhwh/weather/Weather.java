package com.thedynamiclinker.yhwh.weather;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class Weather {
    record Place(String city, String region, String country, double latitude, double longitude) {
        Place(JSONObject json) throws JSONException {
            this(json.getString("name"), json.optString("admin1"), json.optString("country"),
                json.getDouble("latitude"), json.getDouble("longitude"));
        }

        String detail() {
            return region.trim().isEmpty() || region.equals(city) || region.equals(country) ? country
                : country.trim().isEmpty() ? region : region + ", " + country;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("name", city).put("admin1", region).put("country", country)
                .put("latitude", latitude).put("longitude", longitude);
        }
    }

    record Hour(LocalDateTime at, double temperature, int precipitation, int code) {}
    record Day(LocalDate date, double low, double high, int precipitation, int code) {}
    record Forecast(LocalDateTime at, double temperature, double feelsLike, int humidity, double wind,
                    int code, List<Hour> hours, List<Day> days) {}

    enum Mark { CLOUD, FIRE, COLD, SUN }

    private static final String GEOCODING = "https://geocoding-api.open-meteo.com/v1/search";
    private static final String FORECAST = "https://api.open-meteo.com/v1/forecast";

    private Weather() {}

    static List<Place> search(String query) throws IOException, JSONException {
        Uri url = Uri.parse(GEOCODING).buildUpon().appendQueryParameter("name", query)
            .appendQueryParameter("count", "8")
            .appendQueryParameter("language", Locale.getDefault().getLanguage()).build();
        JSONArray results = new JSONObject(get(url)).optJSONArray("results");
        List<Place> places = new ArrayList<>();
        if (results != null) {
            for (int i = 0; i < results.length(); i++) {
                places.add(new Place(results.getJSONObject(i)));
            }
        }
        return places;
    }

    static String fetch(Place place) throws IOException {
        Uri url = Uri.parse(FORECAST).buildUpon()
            .appendQueryParameter("latitude", Double.toString(place.latitude))
            .appendQueryParameter("longitude", Double.toString(place.longitude))
            .appendQueryParameter("current", "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m")
            .appendQueryParameter("hourly", "temperature_2m,weather_code,precipitation_probability")
            .appendQueryParameter("daily", "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max")
            .appendQueryParameter("timezone", "auto").appendQueryParameter("forecast_days", "7").build();
        return get(url);
    }

    static Forecast parse(String payload) throws JSONException {
        JSONObject data = new JSONObject(payload);
        JSONObject current = data.getJSONObject("current");
        LocalDateTime now = LocalDateTime.parse(current.getString("time"));
        JSONObject hourly = data.getJSONObject("hourly");
        JSONArray times = hourly.getJSONArray("time");
        JSONArray temperatures = hourly.getJSONArray("temperature_2m");
        JSONArray codes = hourly.getJSONArray("weather_code");
        JSONArray rain = hourly.getJSONArray("precipitation_probability");
        List<Hour> hours = new ArrayList<>();
        for (int i = 0; i < times.length() && hours.size() < 24; i++) {
            LocalDateTime time = LocalDateTime.parse(times.getString(i));
            if (time.isBefore(now)) continue;
            hours.add(new Hour(time, temperatures.optDouble(i), rain.optInt(i, -1), codes.optInt(i, -1)));
        }

        JSONObject daily = data.getJSONObject("daily");
        JSONArray dates = daily.getJSONArray("time");
        JSONArray lows = daily.getJSONArray("temperature_2m_min");
        JSONArray highs = daily.getJSONArray("temperature_2m_max");
        JSONArray dailyRain = daily.getJSONArray("precipitation_probability_max");
        JSONArray dailyCodes = daily.getJSONArray("weather_code");
        List<Day> days = new ArrayList<>();
        for (int i = 0; i < dates.length(); i++) {
            days.add(new Day(LocalDate.parse(dates.getString(i)), lows.optDouble(i), highs.optDouble(i),
                dailyRain.optInt(i, -1), dailyCodes.optInt(i, -1)));
        }

        return new Forecast(now, current.getDouble("temperature_2m"), current.optDouble("apparent_temperature"),
            current.optInt("relative_humidity_2m", -1), current.optDouble("wind_speed_10m"),
            current.optInt("weather_code", -1), hours, days);
    }

    private static String get(Uri uri) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(uri.toString()).openConnection();
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(12_000);
        connection.setRequestProperty("Accept", "application/json");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("Weather service returned " + connection.getResponseCode());
            }
            try (InputStream input = connection.getInputStream();
                    ByteArrayOutputStream data = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (data.size() + count > 1_000_000) throw new IOException("Weather response is too large");
                    data.write(buffer, 0, count);
                }
                return data.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    static Mark mark(int code, double celsius) {
        if (snow(code)) return Mark.COLD;
        if (code >= 45) return Mark.CLOUD;
        if (celsius <= 0) return Mark.COLD;
        if (celsius >= 30) return Mark.FIRE;
        return code == 2 || code == 3 ? Mark.CLOUD : Mark.SUN;
    }

    static String description(int code) {
        if (snow(code)) return "Snow";
        return switch (code) {
            case 0 -> "Clear";
            case 1 -> "Mostly clear";
            case 2 -> "Partly cloudy";
            case 3 -> "Overcast";
            case 45, 48 -> "Fog";
            case 51, 53, 55 -> "Drizzle";
            case 56, 57, 66, 67 -> "Freezing rain";
            case 61, 63 -> "Rain";
            case 65 -> "Heavy rain";
            case 80, 81, 82 -> "Showers";
            case 95, 96, 97, 99 -> "Thunderstorms";
            default -> "Conditions unavailable";
        };
    }

    private static boolean snow(int code) {
        return code == 71 || code == 73 || code == 75 || code == 77 || code == 85 || code == 86;
    }
}
