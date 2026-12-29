# Epic Shot

An Android app that watches a scene with the phone camera and fires a Sony α7 III over Bluetooth when something happens. Phone and camera stand side by side, pointing the same way. All analysis runs on the phone.

Built on [α-Remote](https://github.com/Staacks/alpharemote) 1.5 by Sebastian Staacks, which provides the pairing and the whole Bluetooth protocol. Its original README is in [README-alpharemote.md](README-alpharemote.md). GPLv3, see [LICENSE](LICENSE).

**State of 0.5.1:** tested in an Android 14 emulator with photos of a smiling person and a cat. Pairing and Test shot work with a real α7 III. So do automatic shots. In the first real session 19 of 25 triggers gave a photo, the other 6 got no focus.

## What it shoots

**People and pets** (default): each of these can fire on its own. Movement of the scene never does.

| Signal | High when |
| --- | --- |
| Smile or laugh | Anyone smiles with open eyes, or laughs |
| Funny face | Wide open or crooked mouth, pout, puffed cheeks, wrinkled nose, a wink. The limits are first estimates |
| People together | Two or more people all look at the camera, or two people overlap as in a hug |
| Jump, hands up | Both hands above the head, or a body moving fast |
| Pet position | A pet is whole, large enough, near the middle and holding still |
| Gemma | Gemma says the picture shows a moment worth a photo (optional, see below) |

Only what lies in the dashed frame on **Live** counts. It stands for what the Sony sees.

**Custom mix:** the weighted average of all detectors, including motion, sudden change and "subject in view". Detectors without a subject in view are left out of the average.

The models are from Google MediaPipe (Apache 2.0) and run on the phone. The app has no network permission.

## Gemma

Epic Shot can also ask Gemma 4 E2B about the scene. It opens the model file that other apps on the phone share, `Documents/Shared/gemma-4-e2b.litertlm`, and only reads it. Android's "All files access" is needed for that.

The fast detectors never wait for Gemma, because a smile is over before it answers. Its yes is one more signal that can fire, for moments the other detectors do not know. An answer that took more than 10 seconds does not fire. Gemma runs in its own process, only when someone is in the picture, and pauses while the phone is hot or its battery low. It needs several GB of memory while running.

## Why no photo?

The card at the top of **Home** and **Live** says what prevents photos and what the detectors are waiting for. **Send diagnostics** on Home and Log shares a text file with settings, scores, connection history and errors. It has no pictures, and Bluetooth addresses are masked.

## How many photos

**Fewer**, **Normal** or **More** on Home sets how clear a moment must be and how long to wait between photos. A moment only ends when its score stays low for 1.5 seconds, so a face that is lost for an instant does not start a new one. If the Sony finds no focus, the app tries once more while the moment lasts.

## Nice poses and views, and your taste

**Nice pose or view** on Home is off at first. When it is on, Gemma decides alone whether a pose or a view is worth a photo, with no smile needed. Its answer takes some seconds, so this suits poses that are held and views, not quick moments. The app does not shoot if the picture has changed since Gemma saw it, and it does not shoot the same pose or view twice in a row.

At each trigger the phone keeps its own picture (the part the Sony should see, from the analysis stream, so smaller than a normal photo). On **Photos** you like or dislike it. After 10 ratings, with at least 3 of each kind, new pictures are compared with the rated ones by scene, posture and expression:

- One that looks like your disliked pictures is held back, also when someone smiles.
- One that looks like your liked pictures can trigger by itself while **Nice pose or view** is on.

This compares pictures; Gemma itself is not retrained. Pictures and ratings stay in the app's private storage and are not backed up. The newest 300 pictures are kept, ratings longer. **Keep only liked** deletes the disliked and unrated pictures, but the app still remembers what you disliked.

## Place the phone

1. Choose **Front** or **Back** under Phone camera. Point that camera the same way as the Sony, and hold the phone in the same orientation (sideways for landscape photos).
2. Open **Live** and compare it with the Sony's screen. Change *Sony sees this much of the phone picture* until the dashed frame shows the same part. Do it again after zooming or changing the lens.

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
4. *Ready again below* must be higher than the quiet level, or the app only fires again after *Another photo while the moment lasts*.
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
- It cannot tell a child from an adult, or which way a pet looks.
- A moment that lasts gives another photo after 20 seconds in Normal (*Another photo while the moment lasts*).
- On an emulator's processor, a Gemma answer takes about 4 seconds. Its speed on a phone's graphics chip has not been measured yet.
- "People together" sees two people in front of each other as close together. Hugs have not been tested with photos.
- Views without people or animals, such as sunsets, only count while **Nice pose or view** is on.
- Small, distant faces are not found. In the test, a face of about 40 pixels in a 1280x960 picture still worked.
- In Custom mix, wind in trees and moving shadows count as motion.
- When the phone gets hot, the app analyses fewer frames.

## Structure

- `epic-core`: plain Kotlin, no Android. Detector interface, motion detector, face and pose rules, scorer, trigger policy, fire sequence, fake camera, tests.
- `app/…/epicshot`: camera analysis, foreground service, settings, screens, and the adapter to α-Remote (`remote/AlphaRemotePort.kt`).
- `app/…/org/staacks/alpharemote`: α-Remote. Changes are marked "Epic Shot".
