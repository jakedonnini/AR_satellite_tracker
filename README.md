<p align="center">
  <img src="docs/images/icon.svg" alt="Sat Tracker icon: a globe circled by one satellite path" width="112">
</p>

<h1 align="center">Sat Tracker</h1>

<p align="center">
  <b>Point your phone at the night sky and find out which satellite you're looking at.</b><br>
  An Android app that plots about 16,000 low-Earth-orbit satellites on a live 3D globe and over your camera view.
</p>

<table align="center">
  <tr>
    <td align="center" width="33%"><img src="docs/images/skyview.jpg" alt="Holding the phone up to the night sky from a rooftop" width="100%"></td>
    <td align="center" width="33%"><img src="docs/images/globe-overhead.jpg" alt="Globe view showing every satellite, the twilight band and two orbit paths" width="100%"></td>
    <td align="center" width="33%"><img src="docs/images/ar-tracking.jpg" alt="AR camera view tracking two Starlink satellites and a plane near the Moon" width="100%"></td>
  </tr>
  <tr>
    <td align="center">Look up</td>
    <td align="center">See what's in orbit</td>
    <td align="center">Identify it</td>
  </tr>
</table>

## Overview

If you watch the night sky for a few minutes, you'll usually see something move: a steady point of light, gliding silently between the stars. I kept seeing these and wondering whether they were really satellites, and if so, which ones.

Stargazing apps are great at naming stars and constellations. I wanted the same thing for satellites: hold up a phone, point at the light, and learn what it is, where it's going, and who launched it.

The app is built around three questions:

1. **Is that really a satellite?** Most moving lights are planes, so the app tracks nearby aircraft too.
2. **Which one is it?** Every active low-Earth-orbit satellite is drawn where it should be in the sky right now.
3. **Could I actually see it?** Hundreds of satellites are above you at any moment, but only a few are bright enough and still in sunlight while your sky is dark. The app works out which.

It has two views. The [globe](#the-globe) shows the whole picture from space, and the [AR camera](#the-ar-camera) shows what's in front of you.

## The globe

<table>
  <tr>
    <td width="50%"><img src="docs/images/globe-overhead.jpg" alt="Globe seen from above the user, with the green twilight band and yellow camera view" width="100%"></td>
    <td width="50%"><img src="docs/images/globe-zoomed-out.jpg" alt="Whole Earth in daylight, with three satellite orbits and the ring marking the edge of the visible sky" width="100%"></td>
  </tr>
  <tr>
    <td align="center">Centred on me, with two satellites locked</td>
    <td align="center">Zoomed out in daylight, with three orbits and the ring that marks how far my sky reaches</td>
  </tr>
</table>

The app opens on a 3D Earth that you can spin and zoom. It answers the question "what's up there, and how much of it can I see?"

### Every satellite, live

Each dot is a real satellite at its current position, moving in real time. Dots are dim when they're out of your sky, cyan when they're above your horizon, and yellow when they're inside your camera's view.

### Your patch of sky

The glowing blue ring around your location marks the edge of what you could possibly see. A satellite 2,000 km up, the top of low Earth orbit, would sit right on your horizon if it were above that ring. Anything beyond it is hidden by the curve of the Earth.

### Where your phone is pointing

The yellow cone rises from your position and follows your phone as you move it. It has the same field of view as the camera, so the satellites inside it are the ones the AR view will show.

### What's visible to the eye

The best time to spot satellites is just after sunset or before sunrise, when the ground is dark but the satellites are still in sunlight. The **green band** is where that's happening now. Satellites in it turn green, and brighter green means easier to see. They turn orange when they're also in your camera's view.

### Day and night

The Earth is lit by the real position of the Sun. The day side shows the surface and the night side shows city lights.

### Orbit paths

Satellites you lock in the AR camera keep their colour here, with one full orbit drawn around the planet.

### Layers

The **Layers** menu turns each part on or off: the visibility colours, the camera cone, the horizon ring, and satellites in or out of view.

## The AR camera

<table>
  <tr>
    <td width="50%"><img src="docs/images/ar-tracking.jpg" alt="AR view with a locked Starlink satellite, its path, a plane and the Moon used as a heading reference" width="100%"></td>
    <td width="50%"><img src="docs/images/ar-focus.jpg" alt="AR view with one satellite in the targeting circle and another locked" width="100%"></td>
  </tr>
  <tr>
    <td align="center">A locked satellite, a passing plane, and the Moon as a reference point</td>
    <td align="center">One satellite in the circle, another already locked</td>
  </tr>
</table>

This is the view to use outside. Satellites are drawn over the live camera at their real position in the sky.

### Identify

Put a satellite in the centre circle and a card shows its name, catalogue number, altitude, distance, speed, and whether it's rising or setting.

### Lock and follow

Tap a satellite to lock it. It gets its own colour and a path across the sky: **dashed** for the last 5 minutes, and **solid** for the next 15, with a dot for each minute. You can lock several at once, and an arrow at the edge of the screen points to any that are out of view.

<table>
  <tr>
    <td width="50%"><img src="docs/images/Sat_targeting.jpg" alt="Phone held up at night with a satellite in the targeting circle" width="100%"></td>
    <td width="50%"><img src="docs/images/Sat_tracking_line.jpg" alt="Phone held up at night showing two satellite paths crossing" width="100%"></td>
  </tr>
  <tr>
    <td align="center">Following a locked satellite through the clear window</td>
    <td align="center">Two satellites crossing paths</td>
  </tr>
</table>

### Will I see it?

The card also gives a plain answer: *Likely visible*, or the reason you won't see it, such as *In Earth's shadow*, *Sky too bright*, *Too low* or *Too faint*. Satellites that pass every test are drawn in green.

### Look closer

When a locked satellite is centred, the overlay clears a window around it so you can look for the real thing in the camera image. A slider magnifies that window up to 8x.

**Analyze** then looks the satellite up online and shows its owner, launch date, launch site, orbit, mission and a photo where one exists. The lookup checks that a result really is about that satellite, and shows less rather than something wrong.

### Sky mapping

<img align="right" src="docs/images/ar-sky-scan.jpg" alt="Sky scan in progress at 56 percent, with the Moon identified as a reference point" width="270">

To label the right dot, the app has to know exactly which way the phone is facing. Phone compasses are poor at this. Metal and buildings nearby can throw them off by many degrees, which is enough to point at the wrong satellite.

So the app can use the sky itself as the compass:

1. **Scan.** You sweep the phone across the sky. Unscanned areas are covered in fog that clears as you go, and a dome shows your progress.
2. **Match.** The app finds bright objects in the camera image and matches them to the known positions of the Sun, Moon, planets and brightest stars.
3. **Lock.** That fixes which way is north. While a reference stays in view, the app keeps correcting for drift.

The reference points in use get small brackets, like the Moon in the first screenshot above.

The screenshot here is from the first night test. The Moon was identified correctly, but its glare was also picked up as three extra points. The detector now filters those out.

<br clear="right">

### Plane tracking

<img src="docs/images/ar-plane.jpg" alt="Close-up of a plane marker labelled NOS7618 beside two tracked satellites" width="100%">

A moving light is more often a plane than a satellite. The app shows live aircraft within 50 km as red plane icons pointing the way they're flying, labelled with flight number and altitude.

Put one in the circle and the card says **"Aircraft, not a satellite"**, with the airline, aircraft type, speed and route. Flight databases often list the wrong route for a flight number, so a route only appears if the plane is actually flying along it.

## How it works

```mermaid
flowchart LR
    A[CelesTrak<br>orbit data] --> B[SGP4 orbit model<br>Orekit]
    G[GPS] --> C
    B --> C[Direction to each<br>satellite and plane]
    S[Gyro, accelerometer,<br>compass] --> H[Phone direction]
    K[Sun, Moon and stars<br>in the camera] --> H
    P[OpenSky<br>aircraft data] --> C
    C --> V[AR camera]
    H --> V
    B --> E[3D globe]
    H --> E
```

1. **Where are the satellites?** The app downloads orbit data for every active satellite from CelesTrak and caches it, so it also works offline. The SGP4 model, run with [Orekit](https://www.orekit.org/), turns that into a position for each one.
2. **Where are you?** GPS gives your location, and each satellite's position becomes a direction in your sky.
3. **Where is the phone pointing?** The motion sensors give the tilt and turn, and the compass or sky map gives north.
4. **Where does it go on screen?** Each direction is projected through the camera's real field of view.

## Engineering challenges

### Finding north

The labels slowly drifted even when the phone was still, so I logged every sensor for four minutes with the phone propped up:

| Source | Heading range over 250 s |
|---|---|
| Gyro only | **0.04°** |
| Compass | **3.3°** |

The gyro was steady and the compass was wandering, while Android still reported its accuracy as "high". Two changes came out of that:

- **The gyro leads.** The compass only corrects it slowly, and only while the measured magnetic field matches what the World Magnetic Model expects at that location. Otherwise the app ignores it.
- **The sky map replaces the compass.** Gravity already gives the height of every object above the horizon, so the only unknown is one rotation. Each possible match between a bright point and a known object suggests a rotation, and the one that explains the most points wins.

### Keeping the overlay on the image

A camera frame is already tens of milliseconds old when it reaches the screen, so labels slid against the picture when panning. The app keeps a short history of the phone's orientation, and draws each frame using the orientation from when it was captured.

### 16,000 satellites on a phone

Running the orbit model for every satellite on every frame would be far too slow. Instead:

- The full catalogue is checked every 20 seconds to find what's near or above the horizon.
- Those satellites, around 800, are recalculated every 2 seconds.
- In between, each frame moves them along their velocity, which stays within 0.05°.

Removing memory allocations from the drawing loop cut garbage collection from about 14 MB/s to 2.5 MB/s.

### Judging what the eye can see

A satellite counts as likely visible when it's in sunlight, your sky is dark, it's at least 10° above the horizon, and its estimated brightness is magnitude 5 or better. Brightness comes from its distance, the angle of the sunlight, and a typical value for its type. The catalogue has no measured brightness, so this is an estimate.

The full reasoning, measurements and rejected options are in the [design document](docs/DESIGN.md).

## Built with

| Area | Tools |
|---|---|
| App | Kotlin, coroutines, Android Views with a custom-drawn overlay |
| Orbits and astronomy | Orekit (SGP4, DE-440 planetary positions) |
| Camera | CameraX, with image analysis for the sky map and zoom |
| Globe | globe.gl and three.js with custom shaders, in a WebView |
| Data | Room, OkHttp, kotlinx.serialization |
| Sensors | Android rotation vectors, magnetometer, fused location |

### Data sources

| Source | Used for |
|---|---|
| [CelesTrak](https://celestrak.org/) | Satellite orbits and catalogue details |
| [The OpenSky Network](https://opensky-network.org/) | Live aircraft positions |
| [adsbdb](https://www.adsbdb.com/) | Flight routes and aircraft types |
| [SatNOGS DB](https://db.satnogs.org/), Wikipedia, Wikidata | Satellite descriptions and photos |
| [SIMBAD](https://simbad.cds.unistra.fr/) | Bright star positions |
| [orekit-data](https://gitlab.orekit.org/orekit/orekit-data) | Earth rotation and planetary data |
| NASA Blue Marble | Earth imagery |

## Project layout

```
app/src/main/java/com/jakedonnini/sattracker/
├── air/        Aircraft positions and route checking
├── ar/         Sky-to-screen projection and focus selection
├── camera/     Camera preview, field of view, zoom lens
├── data/       Satellite, aircraft and lookup clients, local cache
├── geometry/   Coordinate conversions
├── orbit/      Orbit model, visibility, Sun, Moon and star positions
├── sensors/    Heading fusion, magnetic interference check
├── skymap/     Bright object detection, matching, heading solver
└── ui/         AR overlay, globe host, panels
app/src/main/assets/globe/   Globe page
tools/globe/                 Globe bundle build and desktop preview
docs/DESIGN.md               Design document
```

## Build and run

You need Android Studio (or JDK 17+) with the Android SDK, and a physical phone with a camera, GPS, gyroscope and compass. No API keys are needed.

```bash
./gradlew installDebug         # build and install on a connected phone
./gradlew testDebugUnitTest    # run the unit tests
```

The unit tests cover the orbit, projection, visibility, heading and sky-map maths. They include synthetic star fields run through the whole sky-map pipeline, and real captured responses from the aircraft services.

## Status

This is a working prototype, developed and tested on a Pixel 6 Pro. The globe, satellite tracking and plane tracking have been used outdoors.

- **Sky mapping is the newest part.** The Moon works well as a reference. Recent fixes for glare, drift and overlay lag still need a night test.
- **Stars are harder.** Only the brightest show up in a live camera image, so longer exposures during the scan are the likely next step.
- **Aircraft data is limited** to about an hour of AR use a day on OpenSky's free anonymous access.
