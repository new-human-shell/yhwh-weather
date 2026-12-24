package com.thedynamiclinker.yhwh.weather;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;

/** Reversible forecast settings. City, coordinates, raw forecast and login data stay outside tools. */
public final class WeatherProfile {
    private static final String KEY = "weather_profile_v1";
    private WeatherProfile() {}

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid weather setting");
    }

    private static boolean choice(Object v, String... allowed) {
        return Arrays.asList(allowed).contains(v);
    }

    private static void integer(Object v, int lo, int hi) {
        require(v instanceof Number n && n.doubleValue() == n.intValue()
                && n.intValue() >= lo && n.intValue() <= hi);
    }

    private static void shortText(Object v, int limit) {
        require(v instanceof String s && !s.trim().isEmpty() && s.codePointCount(0,s.length()) <= limit
            && !s.matches("(?s).*[\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}\\u202a-\\u202e\\u2066-\\u2069].*"));
    }

    private static void color(Object v) {
        require(v instanceof String s && s.matches("#[A-Fa-f0-9]{6}"));
    }

    private static JSONArray list(Object v, int limit) {
        require(v instanceof JSONArray a && a.length() > 0 && a.length() <= limit);
        return (JSONArray)v;
    }

    private static void names(Object v, int limit, String... allowed) throws JSONException {
        JSONArray a = list(v, limit);
        HashSet<String> seen = new HashSet<>();
        for (int i=0; i<a.length(); ++i) {
            require(choice(a.get(i), allowed) && seen.add(a.getString(i)));
        }
    }

    private static void rule(JSONObject o, boolean alert) throws JSONException {
        if (alert) {
            require(choice(o.get("metric"),"tempC","tempF","windKph","windMph","humidity","rain","nextRain","ageMinutes"));
            require(choice(o.get("op"),">=",">","<=","<"));
            integer(o.get("value"),-500,10000);
            shortText(o.get("text"),100);
            require(o.length()==(o.has("color")?5:4));
            if (o.has("color")) color(o.get("color"));
        } else {
            require("agent".equals(o.get("target")) && o.length() > (o.has("when")?2:1));
            for (Iterator<String> it=o.keys(); it.hasNext();) {
                String k=it.next();
                Object value=o.get(k);
                switch (k) {
                    case "target" -> {}
                    case "when" -> require(choice(value,"connected","disconnected","always"));
                    case "title" -> shortText(value,60);
                    case "subtitle" -> { if (!"".equals(value)) shortText(value,100); }
                    case "size" -> integer(value,12,32);
                    case "subtitleSize" -> integer(value,10,24);
                    case "color","subtitleColor" -> color(value);
                    default -> require(false);
                }
            }
        }
    }

    static JSONObject parse(String raw) throws JSONException {
        require(raw!=null && raw.length()<=32768);
        JSONObject doc=new JSONObject(raw);
        for (Iterator<String> it=doc.keys(); it.hasNext();) {
            String k=it.next();
            Object v=doc.get(k);
            switch (k) {
                case "title","cityButton","refreshButton","hourTitle","dayTitle" -> shortText(v,60);
                case "background","panel","accent","cloud","frost","ink","muted","edge" -> color(v);
                case "textScale" -> integer(v,85,125);
                case "temperatureSize" -> integer(v,36,84);
                case "radius" -> integer(v,0,30);
                case "hours" -> integer(v,1,24);
                case "days" -> integer(v,1,7);
                case "font" -> require(choice(v,"serif","sans-serif","monospace"));
                case "locationMode" -> require(choice(v,"auto","manual"));
                case "units" -> require(choice(v,"C","F","system"));
                case "clock" -> require(choice(v,"12h","24h","system"));
                case "windUnits" -> require(choice(v,"auto","km/h","mph","m/s"));
                case "showNote","showMetrics","showDaily","showHourly","showCurrent" -> require(v instanceof Boolean);
                case "order" -> names(v,3,"current","hourly","daily");
                case "dashboard" -> names(v,6,"feels","wind","humidity","rain","nextRain","low","high");
                case "alerts","ui" -> {
                    boolean alert=k.equals("alerts");
                    JSONArray a=list(v,alert?6:3);
                    for (int i=0; i<a.length(); ++i) rule(a.getJSONObject(i),alert);
                }
                default -> require(false);
            }
        }
        require(doc.optBoolean("showCurrent",true)||doc.optBoolean("showDaily",true)||doc.optBoolean("showHourly",true));
        return doc;
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("weather.tools",Context.MODE_PRIVATE); }

    public static boolean save(Context c,String raw) {
        try {
            JSONObject proposed=parse(raw);
            SharedPreferences p=prefs(c);
            String previous=p.getString(KEY,"{}");
            if (raw.equals(previous)) return true;
            SharedPreferences.Editor edit=p.edit().putString(KEY,raw);
            if (!proposed.optString("units","system").equals(parse(previous).optString("units","system")))
                edit.remove("manualF");
            if (edit.commit() && raw.equals(p.getString(KEY,"{}"))) return true;
            p.edit().putString(KEY,previous).commit();
        } catch (JSONException | RuntimeException invalid) { /* keep the previous layer */ }
        return false;
    }

    static JSONObject active(Context c) {
        try { return parse(prefs(c).getString(KEY,"{}")); }
        catch (JSONException | RuntimeException invalid) { return new JSONObject(); }
    }

    static int color(JSONObject layer,String name,int fallback) {
        return layer.has(name)?Color.parseColor(layer.optString(name)):fallback;
    }

    static boolean fahrenheit(Context c,JSONObject layer) {
        String units=layer.optString("units","system");
        if (units.equals("system"))
            return c.getSharedPreferences("city",0).getBoolean("fahrenheit","US".equals(java.util.Locale.getDefault().getCountry()));
        return prefs(c).getBoolean("manualF","F".equals(units));
    }

    static JSONObject agent(JSONObject layer,boolean connected) {
        JSONArray labels=layer.optJSONArray("ui");
        String state=connected?"connected":"disconnected";
        if (labels!=null) for (int i=labels.length()-1; i>=0; --i) {
            JSONObject label=labels.optJSONObject(i);
            String when=label.optString("when","always");
            if (state.equals(when)||"always".equals(when)) return label;
        }
        return new JSONObject();
    }

    static int nextRain(Weather.Forecast f) {
        int highest=-1;
        for (int i=0; i<Math.min(8,f.hours().size()); i++)
            highest=Math.max(highest,f.hours().get(i).precipitation());
        return highest;
    }

    private static void degrees(JSONObject m,String key,double c) throws JSONException {
        if (Double.isFinite(c)) m.put(key+"C",Math.round(c)).put(key+"F",Math.round(c*1.8+32));
    }

    static JSONObject metrics(Context c,Weather.Forecast f,long updatedAt) throws JSONException {
        JSONObject layer=active(c);
        JSONObject m=new JSONObject().put("ready",f==null?0:1)
            .put("useF",fahrenheit(c,layer)?1:0)
            .put("hourCount",layer.optInt("hours",8)).put("dayCount",layer.optInt("days",7));
        if (f==null) return m;
        degrees(m,"temp",f.temperature());
        degrees(m,"feels",f.feelsLike());
        if (Double.isFinite(f.wind())) m.put("windKph",Math.round(f.wind())).put("windMph",Math.round(f.wind()*0.621371));
        if (f.humidity()>=0) m.put("humidity",f.humidity());
        if (nextRain(f)>=0) m.put("nextRain",nextRain(f));
        if (!f.days().isEmpty()) {
            Weather.Day first=f.days().get(0);
            if (first.precipitation()>=0) m.put("rain",first.precipitation());
            degrees(m,"high",first.high());degrees(m,"low",first.low());
        }
        return m.put("weatherCode",f.code()).put("ageMinutes",Math.max(0,(System.currentTimeMillis()-updatedAt)/60000));
    }

    public static String read(Context context) throws JSONException {
        SharedPreferences cache=context.getSharedPreferences("city",0);
        String raw=cache.getString("forecast",null);
        Weather.Forecast f=null;
        try { if (raw!=null) f=Weather.parse(raw); }
        catch (JSONException | RuntimeException ignored) { /* no usable forecast */ }
        return metrics(context,f,cache.getLong("updated_at",0)).toString();
    }
}
