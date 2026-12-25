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
Weather app. The two apps keep separate data.

On a new install, allow approximate location to get a local forecast without typing. Weather asks Android while the forecast is open. It sends coordinates rounded to 0.01° to Open-Meteo. Android's geocoder can use those rounded coordinates to display a city name. Weather does not send your location to ChatGPT. It does not use a background tracker or IP lookup.

If the city is wrong, tap **Change city** and choose a result. Weather keeps your choice until you tap **Use my location** or ask the agent to switch back. **Keep this city** stops automatic updates to the place. An existing manually chosen city stays selected on upgrade. If Android cannot get a fix, the last saved place or the city picker stays available.

Ask for “Use my location automatically, unless I pick a city.” **Apply with ChatGPT** saves the change and returns to Forecast. **Preview first** shows the proposed change before you install it. The agent can set `options.locationMode` to `auto` or `manual`, or add a button with the `locate` action. These controls respect Android's permission settings and never expose coordinates to generated tools. Use **My snippets** to undo changes. **Version history** keeps up to ten previous tool sets, subject to storage space.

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

## Tools from chat

A tool can include a JavaScript function body in a `plugin` block. It gets a copy of its own saved data and the current event. It returns rows for the app to draw. Running code in a short-lived worker keeps it away from the page, Android bridge and account credentials. The app checks the first view before saving. Bad code leaves the old tool in place. Changes to app settings go through the app's own checks.

Choose a tool's location button to request approximate location, or its file button to pick a text file to read or save. Sharing opens the system chooser. Only use tools you trust with the data you give them. Use history to restore older tools. Restoring a tool cannot take back a file sent or saved outside the app. Adding a new Android capability that the app does not yet expose requires a new build.

### iPhone and iPad

The iOS app uses the Android agent workshop and the same Open-Meteo fields, local cache, forecast settings, alerts, tools, and snippet format. It uses Core Location while open and stores its ChatGPT authorization in the device Keychain. The Safari version uses the same forecast and local workshop. ChatGPT account connection and the native file picker are available in the iOS app. Feature pages run in isolated frames. Android service calls are specific to Android.

On macOS, run `python3 ios/tools/prepare.py ios/Forecast`, then `cd ios && xcodegen generate && open YHWHWeather.xcodeproj`. Select a signing team to run on a phone. The Weather iOS workflow runs the interface tests and exports the unsigned device IPA. For Safari, serve the generated Forecast directory over HTTPS.
