# Epic Shot

An Android app that watches a scene with the phone camera and fires a Sony α7 III over Bluetooth when something happens. Phone and camera stand side by side, pointing the same way. All analysis runs on the phone.

Built on [α-Remote](https://github.com/Staacks/alpharemote) 1.5 by Sebastian Staacks, which provides the pairing and the whole Bluetooth protocol. Its original README is in [README-alpharemote.md](README-alpharemote.md). GPLv3, see [LICENSE](LICENSE).

**State of 0.8.0:** tested in an Android 14 emulator with pictures. 0.6.0 to 0.8.0 have not been tested with a real α7 III yet. With 0.4.0, pairing, Test shot and automatic shots worked on the real camera: 19 of 25 triggers gave a photo, the other 6 got no focus. What changed in 0.6.0 and what to test is in [docs/epic-shot-0.6.0-report.md](docs/epic-shot-0.6.0-report.md).

## What it shoots

Each of these can fire on its own. Movement of the scene never does, and neither does a face that only looks at the camera.

| Signal | High when |
| --- | --- |
| Smile or laugh | Somebody smiles with open eyes, or laughs. In a group it waits up to 3 seconds for the others to look and smile too |
| Funny face (experimental) | Wide open or crooked mouth, pout, puffed cheeks, wrinkled nose, a wink. Off in a new installation, on after an update |
| People together | Two or more people look at the camera and somebody smiles, or two people overlap as in a hug |
| Jump, hands up | Both hands above the head, or a body moving fast |
| Pet position | A pet is whole, large enough, near the middle and holding still |
| Gemma | Gemma says the picture shows a moment worth a photo (optional, see below) |

Only what lies in the dashed frame on **Live** counts. It stands for what the Sony sees.

The models are from Google MediaPipe (Apache 2.0) and run on the phone. The app has no network permission.

## Gemma

Epic Shot can also ask Gemma 4 E2B about the scene. It opens the model file that other apps on the phone share, `Documents/Shared/gemma-4-e2b.litertlm`, and only reads it. Android's "All files access" is needed for that.

The fast detectors never wait for Gemma, because a smile is over before it answers. Its yes is one more signal that can fire, for moments the other detectors do not know. An answer that took more than 10 seconds does not fire. If Gemma hangs or crashes, it is started again after a pause, and Home says so. Gemma runs in its own process, only when someone is in the picture, and pauses while the phone is hot or its battery low. It needs several GB of memory while running.

## Why no photo?

The card at the top of **Home** and **Live** says what prevents photos and what the detectors are waiting for. **Send diagnostics** on Home and Log shares a text file with settings, scores, connection history and errors. It has no pictures, and Bluetooth addresses are masked.

## How many photos

**Fewer**, **Normal** or **More** on Home sets how clear a moment must be and how long to wait between photos. A moment only ends when its score stays low for 1.5 seconds, so a face that is lost for an instant does not start a new one. If the Sony finds no focus, the app tries once more while the moment lasts.

## One or Burst, and focus in advance

**Photos per moment** on Home: *One* presses the shutter briefly, *Burst* holds it for 0.6 seconds. Burst only makes a difference when the Sony is set to continuous shooting.

**Focus in advance** is off at first. When it is on, the Sony already focuses (a half press) while a person or a pet is in the dashed frame, so the photo should come sooner. It lets go 2 seconds after they leave, and focuses again every 10 seconds. It uses more of the camera's battery. The Log shows the usual time to the shutter with and without it, so you can compare.

## Nice poses and views, and your taste

**Nice pose or view** on Home is off at first. When it is on, Gemma is also asked whether a pose or a view is worth a photo, with no smile needed, in addition to the usual moments. Its answer takes some seconds, so this suits poses that are held and views, not quick moments. The app does not shoot if the picture has changed since Gemma saw it, and it does not shoot the same pose or view twice in a row.

At each trigger the phone keeps its own picture (the part the Sony should see, from the analysis stream, so smaller than a normal photo). A second picture shows the moment when the shutter fired. On **Photos** you see both, with the result, and like or dislike it. After a dislike you can say why; *Wrong timing* and *Just a bad picture* do not teach the app anything about the scene. After 10 ratings, with at least 3 of each kind, new pictures are compared with the rated ones by scene, posture and expression:

- One that looks like your disliked pictures is held back, also when someone smiles.
- One that looks like your liked pictures can trigger by itself while **Nice pose or view** is on.

When the app misses a moment, press **I wanted this** on Live or in the notification. The app keeps small pictures of the last 5 seconds, and on Photos you choose the right one. It counts as a liked picture.

This compares pictures; Gemma itself is not retrained. Pictures and ratings stay in the app's private storage and are not backed up. The newest 300 pictures are kept, ratings longer. **Keep only liked** deletes the disliked and unrated pictures, but the app still remembers what you disliked.

## Place the phone

1. Choose **Front** or **Back** under Phone camera. Point that camera the same way as the Sony, and hold the phone in the same orientation (sideways for landscape photos).
2. Press **Start**, open **Live** and set the dashed frame in one of two ways:
   - **Scan the Sony's screen.** With the Sony in its place, hold the back of the phone in front of its screen, press *Take* and drag the four corners to the corners of the picture. Then put the phone in its place. Epic Shot finds that area in its own view.
   - **By hand.** Change *Sony sees this much of the phone picture* in Settings until the dashed frame shows the same part. It is always in the middle.

### How the scan works

The app compares edges in the two pictures, without an AI model. An area only counts when it is clearly the best match, twice in a row. While it looks, no photos are taken, for about 12 seconds once the phone rests and never longer than a minute. If it finds nothing, the whole picture counts, Live and the notification say so, and it looks again every 10 seconds.

When the phone is turned by more than 2 degrees, the app looks for the area again with the same scan. It cannot notice that:

- the Sony was moved or zoomed. Scan again then.
- the phone was only slid sideways without turning.

Phone and Sony should stand close together, looking the same way. Plain walls and repeating patterns do not give it enough to compare. Things close to the camera are shifted a little, because the two do not stand in the same spot. The scan stays on the phone and is not backed up. **Use whole picture** deletes it.

### Firing early

The Sony needs about a second from the command to the shutter. After each picture the app guesses whether the moment will be good one shutter delay later, waits, and learns from what really came. This works in a dry run too and needs no ratings. Likes and dislikes count on top: a disliked photo teaches that what led to it was not worth it.

It is a small logistic regression over the detectors' scores and how they change (`Foresight` in `:epic-core`), not another AI model. It only fires early after it announced 20 moments and at least 75 % of the last ones came true, and stops when that is no longer so. Until then everything works as before. While it expects a moment, it also holds the Sony's focus. It cannot foresee what has no build-up, such as a sudden laugh. So far it was only tested with made-up smiles, where it fired about 0.4 s sooner.

### The phone's own photos

At each moment the phone takes two photos in full quality, one when it decides and one when the Sony fires. On **Photos**, tap a picture to look closely, select the good ones and press **Save to gallery**. They go to the album `Pictures/Auto-taken`, with "Auto-taken" in the file name and in the description. Saving also likes a photo that was not rated. **Send to RawFlow** does the same and opens them there. The full photos of the newest 100 moments are kept.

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
3. Let the action happen. If the red line in the graph comes too late, raise *Fire ahead by* (in Settings, Advanced). If it never comes, lower *Fire at score*.
4. *Ready again below* (in Settings, Advanced) must be higher than the quiet level, or the app only fires again after *Another photo while the moment lasts*.
5. Export the log as CSV to compare settings.
6. Turn Dry run off. The log then shows how long focus and shutter took, which is a good start for *Fire ahead by*.

## Things to test with your camera

| Test | What to look for |
| --- | --- |
| Test shot in AF-S, then in AF-C | "Shot" in the log. I am not certain AF-C reports focus the same way |
| Test shot in MF | "No focus reported", and the camera is not left half-pressed |
| "Focused, but no shot reported" appears | Raise *Hold the shutter for* to 100–200 ms |
| Focus in advance on, several smiles | The camera focuses early, takes the photo, and is never left half-pressed |
| Focus in advance with manual focus, or with the lens covered | A warning, and the camera is released |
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
- When the phone gets hot, the app analyses fewer frames.

## Structure

- `epic-core`: plain Kotlin, no Android. Face, pose and pet rules, the class that decides (`decide/Director.kt`), trigger policy, fire sequence, learning, tests with a fake camera.
- `app/…/epicshot`: camera analysis, foreground service, settings, screens, and the adapter to α-Remote (`remote/AlphaRemotePort.kt`).
- `app/…/org/staacks/alpharemote`: α-Remote. Changes are marked "Epic Shot" and listed in the report. Control by other apps and the custom button editor were removed in 0.6.0.
