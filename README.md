# Epic Shot

An Android app that watches a scene with the phone camera and fires a Sony α7 III over Bluetooth when something happens. Phone and camera stand side by side, pointing the same way. All analysis runs on the phone.

Built on [α-Remote](https://github.com/Staacks/alpharemote) 1.5 by Sebastian Staacks, which provides the pairing and the whole Bluetooth protocol. Its original README is in [README-alpharemote.md](README-alpharemote.md). GPLv3, see [LICENSE](LICENSE).

**State of 0.2.0:** tested in an Android 14 emulator only. Nothing has been tested with a real camera yet.

## What counts as epic

| Signal | High when |
| --- | --- |
| Motion | A large part of the picture changes |
| Sudden change | Motion starts or stops abruptly |
| Smile, eyes open | The best face in view smiles with open eyes |
| Pose | Hands above the head, or a body moving fast, such as a jump |
| Subject in view | A person, an animal or a ball is recognised |

The score is their weighted average, 0 to 1. The last three are left out while nobody is in view. The models are from Google MediaPipe (Apache 2.0) and run on the phone. The app has no network permission.

## Build

Needs JDK 17 and the Android SDK (platform 37). Runs on Android 12 or newer.

    ./gradlew :epic-core:test        # scoring and trigger logic
    ./gradlew :app:connectedDebugAndroidTest   # loads the models on a device
    ./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk

## Pair the α7 III

The camera needs [firmware 3.00 or later](https://helpguide.sony.net/ilc/1720/v1/en/contents/TP0002287120.html).

1. If you use the original α-Remote app, remove the camera there first.
2. On the camera, set MENU → Network → Bluetooth Settings → Bluetooth Function to On, and Bluetooth Rmt Ctrl to On.
3. Open Pairing in the camera's Bluetooth settings.
4. In Epic Shot, tap **Pair camera**, then **Add camera**.
5. Back on Home the camera should show as connected. Tap **Test shot**.

## Camera settings

- AF-S or AF-C, single shot or slow burst. In burst mode one trigger can take several photos, because the Bluetooth feedback is slower than the burst.
- Not manual focus: "Trigger on focus" waits for a focus report that never comes. Epic Shot gives up after a set time, releases the shutter button and warns after two failures in a row. It cannot tell manual focus from an autofocus that found nothing.
- Shutter speed 1/500 or faster.
- Turn off auto power-off. Sony says the camera does not enter power saving while Bluetooth Rmt Ctrl is on.

## Field tuning

1. Leave **Dry run** on and press **Start**. Open **Live**.
2. Watch the score while nothing special happens. Set *Fire at score* clearly above that level.
3. Let the action happen. If the red line in the graph comes too late, raise *Fire ahead by*. If it never comes, lower *Fire at score*.
4. *Ready again below* must be higher than the quiet level, or the app fires once and then waits forever.
5. Export the log as CSV to compare settings.
6. Turn Dry run off. The log then shows how long focus and shutter took, which is a good start for *Fire ahead by*.

## Things to test with your camera

| Test | What to look for |
| --- | --- |
| Test shot in AF-S, then in AF-C | "Shot" in the log. I am not certain AF-C reports focus the same way |
| Test shot in MF | "No focus reported", and the camera is not left half-pressed |
| "Focused, but no shot reported" appears | Raise *Hold the shutter for* to 100–200 ms |
| Camera off for 10 s, then on, five times | It connects again and Test shot works each time |
| 10 minutes with the phone's screen off | The trigger counter keeps rising |

## Known limits

- *Fire ahead by* extends a rising score into the future. It cannot make up for a delay when something happens without warning.
- Reconnecting depends on Android noticing the camera. The upstream project has had trouble with this on some phones.
- **Start** needs the app to be open. After that, Stop and Start also work from the notification, until you press Close.
- Smiles and eyes need a fairly large face. With a wide phone lens, far away people will mostly count through motion and pose.
- The pose and subject detectors follow at most two and five targets.
- Wind in trees and moving shadows count as motion.
- When the phone gets hot, the app analyses fewer frames.

## Structure

- `epic-core`: plain Kotlin, no Android. Detector interface, motion detector, face and pose rules, scorer, trigger policy, fire sequence, fake camera, tests.
- `app/…/epicshot`: camera analysis, foreground service, settings, screens, and the adapter to α-Remote (`remote/AlphaRemotePort.kt`).
- `app/…/org/staacks/alpharemote`: α-Remote. Changes are marked "Epic Shot".
