# YHWH Weather

YHWH Weather is a native Android weather app. Search by city or postal code
to see current conditions, eight hours by default, and a seven-day forecast. Tap
the unit button to switch between Fahrenheit and Celsius. A successful
forecast stays readable when the network is unavailable.

The app sends the search text to [Open-Meteo Geocoding](https://open-meteo.com/en/docs/geocoding-api)
and uses the selected coordinates to request the [Open-Meteo Forecast API](https://open-meteo.com/en/docs).
Location search uses GeoNames data through Open-Meteo. The app uses no Android
location permissions.

## Build

With JDK 21 and Android SDK platform 36 installed, run `make build`. The APK
lands in `build/outputs/apk/debug/yhwh-weather-debug.apk`. Run `make check` for
Android lint. On NixOS, use the provided `shell.nix` for the SDK if needed.

## Agent workshop

YHWH Weather uses the maintained Android package,
`com.thedynamiclinker.yhwh.weather.agent`. Updates use the same signing record and install alongside the retired
Weather app. Pick your city on first launch. The two apps keep separate data.

Tap **Connect agent** even before choosing a city. Try **Rain watch** offline,
or sign in and ask for a change like “Show Celsius, put the week first,
show 12 hours, and display Pack an umbrella when the next eight hours
have at least a 40% chance of rain.” Preview and apply, then tap **Forecast**.
The forecast screen reads back the local display profile. Reminders appear
while viewing the forecast and use the last cached weather data.

You can customize headings, buttons, colors, typography, units, hours, days,
order and dashboard metrics. A manual unit switch is still available.
Weather tools also support persistent local programs such as trackers,
calculators and scorekeepers. Open the editor again to revise, reorder,
disable, undo, export or import your tools. Export contains tool definitions
and their local values. Keep it private and reconnect ChatGPT separately.

An agent request sends the text you enter, the app capabilities and the
definition under revision. Forecast readings, the saved place, coordinates,
account secrets and saved program values stay out of the model prompt.
The sign-in flow uses an Android foreground service during browser approval.
Check Usage settings for credit spending and app limits before manually
retrying a request that reached its plan limit.
