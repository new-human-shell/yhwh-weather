package com.thedynamiclinker.yhwh.weather;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import app.optagent.AgentActivity;
import app.optagent.SettingsAdapter;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WeatherActivity extends Activity {
    private int PAPER;
    private int PANEL;
    private int EDGE;
    private int INK;
    private int MUTED;
    private int ACCENT;
    private int CLOUD;
    private int FROST;
    private Typeface SERIF;
    private JSONObject profile;
    private ScrollView root;
    private static final int AGENT=104;

    private void configure() {
        profile=WeatherProfile.active(this);
        fahrenheit=WeatherProfile.fahrenheit(this,profile);
        SERIF=Typeface.create(profile.optString("font","serif"),Typeface.NORMAL);
        PAPER=WeatherProfile.color(profile,"background",0xff0b0c10);
        PANEL=WeatherProfile.color(profile,"panel",0xff151922);
        EDGE=WeatherProfile.color(profile,"edge",0xff333f54);
        INK=WeatherProfile.color(profile,"ink",0xfffaf2f1);
        MUTED=WeatherProfile.color(profile,"muted",0xffc2c7d2);
        ACCENT=WeatherProfile.color(profile,"accent",0xffff8588);
        CLOUD=WeatherProfile.color(profile,"cloud",0xffa9c9f3);
        FROST=WeatherProfile.color(profile,"frost",0xffbce2f5);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{profile.has("background")?PAPER:0xff17131c,PAPER}));
    }

    private boolean clock24() {
        return switch (profile.optString("clock")) {
            case "12h" -> false;
            case "24h" -> true;
            default -> DateFormat.is24HourFormat(this);
        };
    }

    private void toggleUnits() {
        if ("system".equals(profile.optString("units","system")))
            preferences.edit().putBoolean("fahrenheit",!fahrenheit).apply();
        else WeatherProfile.prefs(this).edit().putBoolean("manualF",!fahrenheit).apply();
        render();
    }

    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if (code!=AGENT || result!=RESULT_OK || data==null) return;
        configure();
        switch (String.valueOf(data.getStringExtra("action"))) {
            case "city" -> chooseCity();
            case "units" -> toggleUnits();
            case "locate" -> locateOnResume=true;
            case "locationMode" -> {
                // An explicit re-apply wins over an earlier city correction even
                // when the underlying mode string stayed the same.
                if (profile.has("locationMode")) preferences.edit().remove("toolLocationMode").apply();
                locateOnResume="auto".equals(profile.optString("locationMode"));
            }
            case "refresh" -> updateWeather();
        }
    }

    private Button agentButton() {
        boolean connected=SettingsAdapter.connected(this);
        JSONObject style=WeatherProfile.agent(profile,connected);
        String title=style.optString("title",connected?"Agent connected":"Connect agent");
        String sub=style.optString("subtitle",connected?"Customize forecast and tools":"Personalize your forecast");
        Button agent=button(title,false,()->startActivityForResult(new Intent(this,AgentActivity.class),AGENT));
        agent.setSingleLine(false);
        agent.setMaxLines(6);
        agent.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        String full=sub.isEmpty()?title:title+"\n"+sub;
        SpannableString caption=new SpannableString(full);
        int flag=Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        int sp=Math.round(getResources().getDisplayMetrics().scaledDensity*style.optInt("size",16));
        caption.setSpan(new AbsoluteSizeSpan(sp),0,title.length(),flag);
        caption.setSpan(new ForegroundColorSpan(WeatherProfile.color(style,"color",ACCENT)),0,title.length(),flag);
        if (!sub.isEmpty()) {
            int small=Math.round(getResources().getDisplayMetrics().scaledDensity*style.optInt("subtitleSize",13));
            caption.setSpan(new AbsoluteSizeSpan(small),title.length()+1,full.length(),flag);
            caption.setSpan(new ForegroundColorSpan(WeatherProfile.color(style,"subtitleColor",MUTED)),title.length()+1,full.length(),flag);
        }
        agent.setText(caption);
        return agent;
    }

    private void alerts() {
        JSONArray rules=profile.optJSONArray("alerts");
        if (rules==null) return;
        final JSONObject values;
        try { values=WeatherProfile.metrics(this,forecast,updatedAt); }
        catch (JSONException bad) { return; }
        for (int i=0; i<rules.length(); i++) {
            JSONObject rule=rules.optJSONObject(i);
            double n=values.optDouble(rule.optString("metric"));
            int cutoff=rule.optInt("value");
            boolean active=switch (rule.optString("op")) {
                case ">=" -> n>=cutoff;
                case "<=" -> n<=cutoff;
                case ">" -> n>cutoff;
                case "<" -> n<cutoff;
                default -> false;
            };
            if (!active) continue;
            TextView banner=text(rule.optString("text"),16,WeatherProfile.color(rule,"color",ACCENT));
            banner.setPadding(dp(16),dp(12),dp(16),dp(12));
            banner.setBackground(shape(PANEL,EDGE,14));
            page.addView(banner,margin(10));
        }
    }

    private void forecastSections() {
        java.util.Set<String> order=new java.util.LinkedHashSet<>();
        JSONArray sections=profile.optJSONArray("order");
        if (sections!=null) for (int i=0; i<sections.length(); ++i) order.add(sections.optString(i));
        order.add("current");order.add("hourly");order.add("daily");
        for (String name:order) {
            switch (name) {
                case "current" -> { if (profile.optBoolean("showCurrent",true)) page.addView(currentCard(),margin(12)); }
                case "hourly" -> { if (profile.optBoolean("showHourly",true) && !forecast.hours().isEmpty()) page.addView(hourly(),margin(18)); }
                case "daily" -> { if (profile.optBoolean("showDaily",true) && !forecast.days().isEmpty()) page.addView(daily(),margin(18)); }
            }
        }
    }
    private static final int MATCH = -1, WRAP = -2;
    private static final long FRESHNESS = 15 * 60 * 1000;
    private final ExecutorService requests = Executors.newFixedThreadPool(2);

    private SharedPreferences preferences;
    private LinearLayout page;
    private Weather.Place place;
    private Weather.Forecast forecast;
    private long updatedAt;
    private int forecastRequest;
    private boolean fahrenheit;
    private boolean loading;
    private String failure;

    private static final int LOCATION_PERMISSION = 105;
    private Nearby nearby;
    private boolean requesting, locating, locateOnResume, choosing;
    private String locationNote;
    private long lastAttempt;
    private int lookup;

    // A prior install with a hand-picked city should stay put until asked.
    private void initializeLocation() {
        nearby = new Nearby(this);
        if (!preferences.contains("locationDefault")) {
            SharedPreferences.Editor edit = preferences.edit().putString("locationDefault", place==null?"auto":"manual");
            if (place!=null) edit.putString("manualPlace",preferences.getString("place",null));
            edit.apply();
        }
    }

    private boolean automatic() {
        String fallback=preferences.getString("locationDefault","auto");
        return "auto".equals(preferences.getString("locationOverride",profile.optString("locationMode",fallback)));
    }

    // Match the current set of tools on return from an edit, import or undo.
    private void reconcileMode() {
        String mode=profile.optString("locationMode","");
        if (mode.equals(preferences.getString("toolLocationMode",""))) return;
        preferences.edit().putString("toolLocationMode",mode).remove("locationOverride").apply();
        cancelLookup();
        lastAttempt=0;
        locationNote=null;
        if (!automatic()) {
            String old=preferences.getString("manualPlace",null);
            if (old!=null) try {
                Weather.Place original=new Weather.Place(new JSONObject(old));
                if (!original.equals(place)) select(original);
            } catch (JSONException ignored) { /* Keep the last usable forecast. */ }
        }
    }

    private void setMode(String mode) {
        SharedPreferences.Editor edit=preferences.edit();
        if (profile.has("locationMode")) edit.putString("locationOverride",mode);
        else edit.putString("locationDefault",mode).remove("locationOverride");
        edit.apply();
    }

    private void pin(Weather.Place city) {
        cancelLookup();
        setMode("manual");
        locationNote=null;
        try { preferences.edit().putString("manualPlace",city.json().toString()).apply(); }
        catch (JSONException ignored) { preferences.edit().remove("manualPlace").apply(); }
        if (!city.equals(place)) select(city);
        else render();
    }

    private void cancelLookup() {
        lookup++;
        locating=false;
        nearby.cancel();
    }

    private boolean locationAllowed() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean serviceOff() {
        android.location.LocationManager manager=getSystemService(android.location.LocationManager.class);
        if (manager==null || Build.VERSION.SDK_INT<28) return false;
        try { return !manager.isLocationEnabled(); }
        catch (RuntimeException unavailable) { return false; }
    }

    private void openLocationSettings(boolean app) {
        lastAttempt=0;
        Intent intent=app ? new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:"+getPackageName())) : new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        try { startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException ignored) {
            locationUnavailable(app?"Open Settings and allow location for Weather.":"Turn on Location in Android Settings.");
        }
    }

    private void locate(boolean explicit) {
        if (requesting || choosing || isFinishing() || isDestroyed()) return;
        if (explicit) setMode("auto");
        if (!automatic()) return;
        if (!locationAllowed()) {
            if (preferences.getBoolean("locationAsked",false)) {
                if (!explicit) { locationUnavailable("Location permission is off."); return; }
                if (!shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_COARSE_LOCATION)) {
                    locationUnavailable("Allow approximate location in Settings to use your position.");
                    openLocationSettings(true);
                    return;
                }
            }
            requesting=true;
            preferences.edit().putBoolean("locationAsked",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION},LOCATION_PERMISSION);
            return;
        }
        if (serviceOff()) {
            locationUnavailable("Location is turned off on this phone.");
            if (explicit) openLocationSettings(false);
            return;
        }
        if (locating) return;
        lastAttempt=android.os.SystemClock.elapsedRealtime();
        locating=true;
        locationNote=null;
        render();
        int ticket=++lookup;
        nearby.start(result -> {
            if (ticket!=lookup || !automatic() || isDestroyed() || isFinishing()) return;
            locating=false;
            if (result==null || !locationAllowed()) { locationUnavailable("Couldn’t find your location."); return; }
            locationNote="Using approximate location";
            if (place!=null && place.latitude()==result.latitude() && place.longitude()==result.longitude()) {
                place=result;
                try { preferences.edit().putString("place",result.json().toString()).apply(); }
                catch (JSONException ignored) {}
                render();
                if (explicit || forecast==null || System.currentTimeMillis()-updatedAt>=FRESHNESS) refresh();
            } else select(result);
        });
    }

    private void locationUnavailable(String why) {
        lastAttempt=0;
        locationNote=why+(place==null?" Choose a city or try again.":" Showing the saved place.");
        render();
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if (code!=LOCATION_PERMISSION) return;
        requesting=false;
        if (!automatic()) return;
        if (!locationAllowed()) locationUnavailable("Location permission is off.");
        else locate(false);
    }

    private void locationControls() {
        if (locating) page.addView(text("Locating…",14,MUTED),margin(6));
        else if (locationNote!=null) page.addView(text(locationNote,14,MUTED),margin(6));
        if (!locating && (!automatic() || place==null || !"Using approximate location".equals(locationNote))) {
            String label="Use my location";
            if (automatic() && !locationAllowed()) {
                label=preferences.getBoolean("locationAsked",false) && !requesting &&
                    !shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    ? "Open location permission settings" : "Allow approximate location";
            } else if (automatic() && serviceOff()) label="Turn on location";
            page.addView(button(label,false,()->locate(true)),margin(8));
            page.addView(text("Uses approximate location while open. Open-Meteo receives rounded coordinates for your forecast.",13,MUTED),margin(4));
        } else if (automatic() && place!=null) {
            page.addView(button("Keep this city",false,()->pin(place)),margin(6));
        }
    }

    private void updateWeather() {
        if (automatic()) locate(true);
        else if (place!=null) refresh();
        else chooseCity();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("city", MODE_PRIVATE);
        try {
            String saved = preferences.getString("place", null);
            if (saved != null) place = new Weather.Place(new JSONObject(saved));
            String cached = preferences.getString("forecast", null);
            if (place != null && cached != null) forecast = Weather.parse(cached);
            updatedAt = preferences.getLong("updated_at", 0);
        } catch (JSONException | RuntimeException invalid) {
            // A damaged cache can be replaced by a successful forecast request.
        }

        initializeLocation();
        root = new ScrollView(this);
        root.setFillViewport(true);
        root.setFitsSystemWindows(true);
        FrameLayout cap = new FrameLayout(this);
        page = column();
        page.setPadding(dp(20), dp(18), dp(20), dp(24));
        FrameLayout.LayoutParams width = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cap.addView(page, width);
        cap.addOnLayoutChangeListener((view, left, top, right, bottom, a, b, c, d) -> {
            int target = Math.min(dp(560), right - left);
            if (target > 0 && width.width != target) {
                width.width = target;
                page.setLayoutParams(width);
            }
        });
        root.addView(cap);
        setContentView(root);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        configure();
        reconcileMode();
        render();
        if (locateOnResume) {
            locateOnResume=false;
            locate(true);
        } else if (automatic()) {
            if (!requesting && !choosing && !locating && (lastAttempt==0 || !locationAllowed() || serviceOff()
                    || android.os.SystemClock.elapsedRealtime()-lastAttempt>=120000)) locate(false);
        } else if (place!=null && System.currentTimeMillis()-updatedAt>=FRESHNESS) refresh();
    }

    @Override protected void onStop() {
        if (locating) { cancelLookup(); lastAttempt=0; }
        super.onStop();
    }

    @Override protected void onDestroy() {
        cancelLookup();
        requests.shutdownNow();
        super.onDestroy();
    }

    private void render() {
        configure();
        page.removeAllViews();
        LinearLayout header = row();
        TextView title = text(profile.optString("title",getString(R.string.app_name)), 28, INK);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        Button units = button(fahrenheit ? "°F" : "°C", false, this::toggleUnits);
        units.setContentDescription(fahrenheit ? "Fahrenheit. Switch to Celsius" : "Celsius. Switch to Fahrenheit");
        header.addView(units);
        page.addView(header);
        page.addView(agentButton(),margin(12));

        if (place == null) {
            LinearLayout empty = scene(Weather.Mark.FIRE, Gravity.CENTER_VERTICAL);
            empty.setMinimumHeight(dp(200));
            empty.setGravity(Gravity.BOTTOM | Gravity.START);
            empty.addView(button(profile.optString("cityButton","Choose a city"), true, this::chooseCity), new LinearLayout.LayoutParams(WRAP, WRAP));
            if(!automatic()) empty.addView(text(getString(R.string.yhwh_choose_city), 14, INK), margin(8));
            locationControls();
            page.addView(empty, margin(20));
            return;
        }

        LinearLayout location = row();
        LinearLayout city = column();
        city.addView(text(place.city(), 21, INK));
        if (!place.detail().trim().isEmpty()) city.addView(text(place.detail(), 13, MUTED));
        location.addView(city, new LinearLayout.LayoutParams(0, WRAP, 1));
        location.addView(button(profile.optString("cityButton","Change city"), false, this::chooseCity));
        page.addView(location, margin(16));
        locationControls();

        if (forecast != null) alerts();
        if (loading) page.addView(text("Updating forecast…", 14, MUTED), margin(10));
        if (failure != null) {
            LinearLayout failed = card();
            failed.addView(text(failure, 14, INK));
            failed.addView(button("Try again", true, this::updateWeather), margin(10));
            page.addView(failed, margin(12));
        }
        if (forecast == null) return;

        forecastSections();
        LinearLayout footer = row();
        Button source = button("Open-Meteo", false, () -> {
            Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"));
            try {
                startActivity(open);
            } catch (ActivityNotFoundException ignored) {
                android.widget.Toast.makeText(this, "No browser is available.", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        footer.addView(source);
        View gap = new View(this);
        footer.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        footer.addView(button(profile.optString("refreshButton","Refresh"), false, this::updateWeather));
        page.addView(footer, margin(12));
    }

    private View currentCard() {
        Weather.Mark mark = Weather.mark(forecast.code(), forecast.temperature());
        LinearLayout card = column();
        card.setBackground(shape(PANEL, EDGE, 20));
        LinearLayout hero = scene(mark, Gravity.BOTTOM);
        hero.setMinimumHeight(dp(164));
        hero.setGravity(Gravity.CENTER_VERTICAL);
        TextView degrees = text(temperature(forecast.temperature()), profile.optInt("temperatureSize",66), INK);
        degrees.setTypeface(SERIF);
        degrees.setIncludeFontPadding(false);
        hero.addView(degrees);
        LinearLayout condition = row();
        condition.addView(new WeatherMark(this, mark), new LinearLayout.LayoutParams(dp(43), dp(38)));
        TextView description = text(Weather.description(forecast.code()), 18, switch (mark) {
            case CLOUD -> CLOUD;
            case COLD -> FROST;
            case FIRE, SUN -> ACCENT;
        });
        LinearLayout.LayoutParams descriptionSpace = new LinearLayout.LayoutParams(0, WRAP, 1);
        descriptionSpace.setMarginStart(dp(4));
        condition.addView(description, descriptionSpace);
        hero.addView(condition, margin(4));
        card.addView(hero);
        String windUnit=profile.optString("windUnits","auto");
        if (windUnit.equals("auto")) windUnit=fahrenheit?"mph":"km/h";
        double multiplier=switch (windUnit) { case "mph" -> 0.621371; case "m/s" -> 1/3.6; default -> 1; };
        String wind=Double.isFinite(forecast.wind())?Math.round(forecast.wind()*multiplier)+" "+windUnit:"—";
        String humidity = forecast.humidity() < 0 ? "—" : forecast.humidity() + "%";
        LinearLayout details = column();
        details.setPadding(dp(16), dp(12), dp(16), dp(14));
        int message = switch (mark) {
            case CLOUD -> R.string.yhwh_cloud;
            case FIRE -> R.string.yhwh_fire;
            case COLD -> R.string.yhwh_cold;
            case SUN -> R.string.yhwh_clear;
        };
        TextView note = text(getString(message), 16, INK);
        note.setTypeface(SERIF, Typeface.ITALIC);
        if (profile.optBoolean("showNote",true)) details.addView(note);
        if (profile.optBoolean("showMetrics",true)) {
            JSONArray choices=profile.optJSONArray("dashboard");
            if (choices==null) choices=new JSONArray().put("feels").put("wind").put("humidity");
            Weather.Day first=forecast.days().isEmpty()?null:forecast.days().get(0);
            LinearLayout group=null;
            for (int i=0; i<choices.length(); i++) {
                if (i%3==0) {
                    group=row();
                    group.setGravity(Gravity.TOP);
                    details.addView(group, margin(12));
                }
                switch (choices.optString(i)) {
                    case "feels" -> metric(group,"Feels like",temperature(forecast.feelsLike()));
                    case "wind" -> metric(group,"Wind",wind);
                    case "humidity" -> metric(group,"Humidity",humidity);
                    case "rain" -> metric(group,"Rain",first==null?"—":rainChance(first.precipitation()));
                    case "nextRain" -> metric(group,"Rain · 8h",rainChance(WeatherProfile.nextRain(forecast)));
                    case "low" -> metric(group,"Low",first==null?"—":temperature(first.low()));
                    case "high" -> metric(group,"High",first==null?"—":temperature(first.high()));
                }
            }
        }
        String timestamp = forecast.at().format(DateTimeFormatter.ofPattern(
            clock24() ? "MMM d · HH:mm" : "MMM d · h:mm a", Locale.getDefault()));
        details.addView(text("As of " + timestamp + " local time", 12, MUTED), margin(10));
        card.addView(details);
        return card;
    }

    private void metric(LinearLayout parent, String name, String value) {
        LinearLayout group = column();
        group.addView(text(name, 13, MUTED));
        group.addView(text(value, 16, INK));
        parent.addView(group, new LinearLayout.LayoutParams(0, WRAP, 1));
    }

    private View hourly() {
        LinearLayout section = column();
        int count=Math.min(profile.optInt("hours",8),forecast.hours().size());
        section.addView(sectionTitle(profile.optString("hourTitle",count==8?"Next eight hours":count==1?"Next hour":"Next "+count+" hours")));
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout hours = row();
        hours.setGravity(Gravity.TOP);
        DateTimeFormatter format = DateTimeFormatter.ofPattern(
            clock24() ? "HH:mm" : "h a", Locale.getDefault());
        for (Weather.Hour hour : forecast.hours().subList(0,count)) {
            LinearLayout item = column();
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setBackground(shape(PANEL, EDGE, 13));
            item.setPadding(dp(4), dp(10), dp(4), dp(10));
            String time = hour.at().format(format);
            item.addView(text(time, 13, MUTED), new LinearLayout.LayoutParams(WRAP, WRAP));
            item.addView(new WeatherMark(this, Weather.mark(hour.code(), hour.temperature())),
                new LinearLayout.LayoutParams(dp(37), dp(37)));
            item.addView(text(temperature(hour.temperature()), 16, INK), new LinearLayout.LayoutParams(WRAP, WRAP));
            String rain = rainChance(hour.precipitation());
            item.addView(text(rain, 12, CLOUD), new LinearLayout.LayoutParams(WRAP, WRAP));
            item.setContentDescription(time + ", " + Weather.description(hour.code()) + ", "
                + temperature(hour.temperature()) + ", precipitation " + rain);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(77), WRAP);
            params.setMarginEnd(dp(7));
            hours.addView(item, params);
        }
        strip.addView(hours);
        section.addView(strip, margin(10));
        return section;
    }

    private View daily() {
        LinearLayout box = card();
        int count=Math.min(profile.optInt("days",7),forecast.days().size());
        box.addView(sectionTitle(profile.optString("dayTitle",count==7?"Seven days":count==1?"Today":count+" days")));
        LinearLayout key = row();
        key.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        addAligned(key, "Rain", MUTED, 48);
        addAligned(key, "Low", MUTED, 40);
        addAligned(key, "High", MUTED, 40);
        box.addView(key, margin(8));
        LocalDate today = forecast.at().toLocalDate();
        DateTimeFormatter name = DateTimeFormatter.ofPattern("EEE", Locale.getDefault());
        for (Weather.Day day : forecast.days().subList(0,count)) {
            LinearLayout line = row();
            String label = day.date().equals(today) ? "Today" : day.date().format(name);
            line.addView(text(label, 15, INK), new LinearLayout.LayoutParams(0, WRAP, 1));
            line.addView(new WeatherMark(this, Weather.mark(day.code(), day.high())),
                new LinearLayout.LayoutParams(dp(36), dp(36)));
            String rain = rainChance(day.precipitation());
            addAligned(line, rain, CLOUD, 48);
            String low = temperature(day.low());
            String high = temperature(day.high());
            addAligned(line, low, FROST, 40);
            addAligned(line, high, ACCENT, 40);
            line.setContentDescription(label + ", " + Weather.description(day.code()) + ", precipitation "
                + rain + ", low " + low + ", high " + high);
            box.addView(line, margin(5));
        }
        return box;
    }

    private void addAligned(LinearLayout row, String value, int color, int width) {
        TextView label = text(value, 15, color);
        label.setGravity(Gravity.END);
        row.addView(label, new LinearLayout.LayoutParams(dp(width), WRAP));
    }

    private void chooseCity() {
        choosing=true;
        cancelLookup();
        LinearLayout content = column();
        content.setPadding(dp(20), dp(8), dp(20), dp(10));
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("City or postal code");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        content.addView(input, new LinearLayout.LayoutParams(MATCH, WRAP));
        TextView status = text("", 14, MUTED);
        LinearLayout results = column();
        ScrollView matches = new ScrollView(this);
        matches.addView(results);
        content.addView(status, margin(6));
        matches.setVisibility(View.GONE);
        content.addView(matches, new LinearLayout.LayoutParams(MATCH, dp(225)));

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Choose a city").setView(content)
            .setNegativeButton("Cancel", null).setPositiveButton("Search", null).create();
        int[] request = { 0 };
        Runnable search = () -> {
            String query = input.getText().toString().trim();
            int id = ++request[0];
            results.removeAllViews();
            matches.setVisibility(View.GONE);
            if (query.length() < 2) {
                status.setText("Enter at least two characters.");
                return;
            }
            status.setText("Searching…");
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
            requests.execute(() -> {
                try {
                    var found = Weather.search(query);
                    runOnUiThread(() -> {
                        if (!dialog.isShowing() || id != request[0]) return;
                        status.setText(found.isEmpty() ? "No places found." : "Location data from GeoNames");
                        matches.setVisibility(found.isEmpty() ? View.GONE : View.VISIBLE);
                        for (Weather.Place result : found) {
                            String detail = result.detail();
                            Button option = button(detail.trim().isEmpty() ? result.city() : result.city() + "\n" + detail,
                                false, () -> { dialog.dismiss(); pin(result); });
                            option.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                            results.addView(option, margin(5));
                        }
                    });
                } catch (IOException | JSONException | RuntimeException error) {
                    runOnUiThread(() -> {
                        if (dialog.isShowing() && id == request[0]) status.setText("Search unavailable. Try again.");
                    });
                }
            });
        };
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            search.run();
            return true;
        });
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.setOnDismissListener(d -> { choosing=false; render(); });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> search.run());
        input.requestFocus();
    }

    private void select(Weather.Place chosen) {
        place = chosen;
        forecast = null;
        loading = false;
        updatedAt = 0;
        SharedPreferences.Editor cache = preferences.edit().remove("forecast").remove("updated_at");
        try {
            cache.putString("place", chosen.json().toString());
        } catch (JSONException invalid) {
            cache.remove("place");
        }
        cache.apply();
        refresh();
    }

    private void refresh() {
        if (place == null || loading) return;
        Weather.Place requested = place;
        int id = ++forecastRequest;
        loading = true;
        failure = null;
        render();
        requests.execute(() -> {
            try {
                String data = Weather.fetch(requested);
                Weather.Forecast result = Weather.parse(data);
                runOnUiThread(() -> {
                    if (id != forecastRequest || isDestroyed()) return;
                    forecast = result;
                    updatedAt = System.currentTimeMillis();
                    preferences.edit().putString("forecast", data).putLong("updated_at", updatedAt).apply();
                    loading = false;
                    render();
                });
            } catch (IOException | JSONException | RuntimeException error) {
                runOnUiThread(() -> {
                    if (id != forecastRequest || isDestroyed()) return;
                    failure = forecast == null ? "Forecast unavailable. Check your connection and try again."
                        : "Live update unavailable. Showing the last saved forecast.";
                    loading = false;
                    render();
                });
            }
        });
    }

    private String temperature(double celsius) {
        if (!Double.isFinite(celsius)) return "—";
        return Math.round(fahrenheit ? celsius * 1.8 + 32 : celsius) + "°";
    }

    private static String rainChance(int percent) { return percent < 0 ? "—" : percent + "%"; }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card() {
        LinearLayout layout = column();
        layout.setBackground(shape(PANEL, EDGE, 20));
        layout.setPadding(dp(16), dp(16), dp(16), dp(16));
        return layout;
    }

    private LinearLayout scene(Weather.Mark mark, int horizonGravity) {
        LinearLayout layout = column();
        int skyColor = switch (mark) {
            case CLOUD -> 0xff213752;
            case FIRE -> 0xff531d29;
            case COLD -> 0xff1c3142;
            case SUN -> 0xff342637;
        };
        int horizonColor = switch (mark) {
            case CLOUD -> CLOUD;
            case COLD -> FROST;
            case FIRE, SUN -> ACCENT;
        };
        GradientDrawable sky = new GradientDrawable(GradientDrawable.Orientation.BL_TR,
            new int[] { PAPER, skyColor });
        sky.setCornerRadius(dp(profile.optInt("radius",20)));
        sky.setStroke(dp(1), EDGE);
        Drawable horizon = getDrawable(R.drawable.mountain_horizon).mutate();
        horizon.setTint(horizonColor);
        LayerDrawable scene = new LayerDrawable(new Drawable[] { sky, horizon });
        scene.setLayerSize(1, dp(200), dp(128));
        scene.setLayerGravity(1, Gravity.END | horizonGravity);
        scene.setLayerInsetEnd(1, dp(10));
        layout.setBackground(scene);
        layout.setPadding(dp(16), dp(12), dp(16), dp(16));
        return layout;
    }

    private TextView sectionTitle(String title) {
        TextView view = text(title, 21, INK);
        view.setTypeface(SERIF);
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    private LinearLayout.LayoutParams margin(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(top);
        return params;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size*profile.optInt("textScale",100)/100f);
        if (profile.has("font")) view.setTypeface(SERIF);
        view.setTextColor(color);
        return view;
    }

    private Button button(String title, boolean primary, Runnable action) {
        Button view = new Button(this);
        view.setText(title);
        view.setAllCaps(false);
        view.setTextColor(primary ? PAPER : ACCENT);
        view.setMinWidth(dp(48));
        view.setMinHeight(dp(48));
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),
            shape(primary ? ACCENT : PANEL, EDGE, 12), null));
        view.setOnClickListener(button -> action.run());
        return view;
    }

    private GradientDrawable shape(int fill, int edge, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(profile.optInt("radius",radius)));
        drawable.setStroke(dp(1), edge);
        return drawable;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
