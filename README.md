# Sat Tracker

An Android app that overlays low-Earth-orbit satellites on the live camera view. You point your phone at the sky to see what's overhead, where it's heading and what it is.

<p align="center">
  <img src="docs/images/skyview.jpg" alt="Holding the phone up to the night sky from a rooftop to find satellites overhead" width="420">
</p>

> **Status:** early prototype. The app opens on a 3D globe showing every LEO satellite and your camera's view, then switches to an AR camera overlay where you can focus and lock satellites. Pointing accuracy still needs an outdoor night test. See [docs/DESIGN.md](docs/DESIGN.md).

## How it works

1. **GPS** locates the observer.
2. **CelesTrak** orbital elements are propagated with **SGP4** ([Orekit](https://www.orekit.org/)) to get each satellite's azimuth and elevation.
3. **Device sensors** give the camera's look direction.
4. The satellites in view are **projected onto the camera preview** with info cards.

## In use

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/Sat_targeting.jpg" alt="AR view with a satellite centred in the targeting circle, its orbit track drawn across the sky" width="100%"><br>
      <b>Targeting.</b> Centre a satellite in the circle to focus it, then tap to lock. Its orbit track is drawn across the sky, and the slider zooms in on it.
    </td>
    <td align="center" width="50%">
      <img src="docs/images/Sat_tracking_line.jpg" alt="AR view tracking two satellites crossing paths, with orbit lines and an info card" width="100%"><br>
      <b>Tracking.</b> Locked satellites keep their own colour and orbit line. The info card shows altitude, range, speed and whether it can be seen.
    </td>
  </tr>
</table>

## Project layout

```
app/src/main/java/com/jakedonnini/sattracker/
├── MainActivity.kt
├── data/       CelesTrak OMM client, Room cache, repository
├── orbit/      Orekit setup, OMM → TLE, SGP4 sky model
├── geometry/   Pure pointing math (boresight, az/el, separation)
├── camera/     CameraX preview + field of view
├── sensors/    Fused location, rotation-vector attitude
├── ar/         Sky → pixel projection, focus selection
└── ui/         SkyViewModel, AR overlay view
app/src/main/assets/globe/         Globe screen page (globe.gl + three.js bundle, textures, globe.js)
app/src/main/assets/orekit-data/   Orekit reference data (leap seconds, EOP, ephemerides)
tools/globe/                       Builds the globe bundle; dev-server.mjs previews the page on desktop
docs/                              Design docs
```

## Building

Requirements: Android Studio (or JDK 17+) and the Android SDK (compileSdk 35).

```bash
./gradlew assembleDebug        # build the APK
./gradlew testDebugUnitTest    # JVM unit tests
./gradlew installDebug         # install on a connected device
```

The app needs a physical device with a camera, GPS, gyroscope and magnetometer. Emulators can't meaningfully test the pointing.

## Data sources

- Orbital elements: [CelesTrak GP data](https://celestrak.org/NORAD/documentation/gp-data-formats.php)
- Orekit data: [orekit-data](https://gitlab.orekit.org/orekit/orekit-data)
