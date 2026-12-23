package app.optagent;

import android.content.Context;
import com.thedynamiclinker.yhwh.weather.WeatherProfile;
import org.json.JSONException;

/** No place names, coordinates, forecast documents or credentials cross this interface. */
public final class SettingsAdapter {
    private SettingsAdapter() {}
    public static boolean connected(Context c) { return ChatAssistant.connected(c); }
    public static String read(Context c) throws JSONException { return WeatherProfile.read(c); }
    public static boolean apply(Context c,String options) { return WeatherProfile.save(c,options); }
}
