# Calm Route

Plans driving routes that avoid turning across traffic, traffic lights and U-turns, then navigates them in Google Maps.
A floating button over Google Maps lets you change the options and re-route from where you are.

Google Maps doesn't let other apps change how it picks routes. Calm Route plans its own route on
OpenStreetMap data and gives Google Maps up to 9 stops that keep it on that route.

## Install

1. On your phone (Android 11 or later), open this repo's Releases page and download the newest
   `calm-route-<version>.apk`.
2. Tap it, and allow "install unknown apps" if asked.
3. Allow precise location, and tap "Allow the floating button over Google Maps".
4. Tap "Save Australia map" (best on Wi-Fi), so planning doesn't have to download streets for each trip.

## Use

1. Type an address and pick a suggestion, or tap the pin button to find the place in Google Maps.
   In Google Maps, open the place, tap Share and pick "Go here" or "Start here" (Calm Route).
   Leave the start empty to use your current location.
2. Compare the calm route with the fastest, then tap Start in Google Maps. With a different start, Google Maps
   shows the route instead, because it only navigates from where you are.
3. If you leave the route, tap the floating button and "Re-route from here". Do this when parked.

## Limits

- No live traffic: Google Maps shows it, but Calm Route can't plan around it.
- Google Maps announces the steering points as stops, and may still choose its own way between them.
- Lights and turn restrictions are only as good as OpenStreetMap in your area. Timed restrictions are ignored.
- Trips up to 150 km. Beyond 12 km, small streets are only considered near each end.
- Address suggestions need a connection, and only cover the country you are in. They use the phone's address lookup, which finds addresses better than
  business names; use the pin button for those.
- Without the saved map, or outside Australia, the area around your trip is sent to the public Overpass server
  (overpass-api.de) to download roads.

## Code

Every push to `main` builds an APK and publishes it under Releases (`.github/workflows/build-apk.yml`).
It is signed with the `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` repository secrets (key alias `calmroute`).

- `router/`: route planning in plain Kotlin. Test without an Android SDK: `./gradlew -ProuterOnly :router:test`
- `mapbuilder/`: packs a region's roads into the file the app saves. `.github/workflows/build-map.yml` rebuilds
  Australia monthly from the Geofabrik extract and publishes it under the `map-australia` release.
- `app/`: the Android app. Penalties for each option level are in `Preferences.weights` in `Router.kt`.

Road data © OpenStreetMap contributors, available under the Open Database Licence.
