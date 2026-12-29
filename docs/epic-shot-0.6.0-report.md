# Epic Shot 0.6.0 report

Date: 29 December 2026. Branch `epic-shot-0.6.0`, built on 0.5.1 (`e679bfc`). Not merged into `main`.

**In short:** all seven stages are done. 104 unit tests and 8 tests in the emulator pass. **Nothing in 0.6.0 has been tried on your phone or with the Sony.** Focus in advance and Burst are the parts that need your camera most.

Your prompt was written for 0.5.0. I built on 0.5.1, so "Keep only liked" is still there.

## Changelog

### Stage 1: no silent failures (`6d66ebc`)

- Changing a setting no longer resets the pause between photos.
- A failed shot no longer uses up the moment. After no focus or no shutter there is one more try. After a lost connection it tries again when the Sony is back, at most 3 times per moment.
- If the Sony is not ready, the app does not fire and starts no pause. It logs this at most every 30 seconds.
- The age limit follows the speed of the phone (2.5 times the median model time, 700 to 2000 ms). Live shows model time, results per second and the limit. The status card says when the phone is too slow.
- Gemma has time limits (90 s to load, 15 s to answer) and is started again after 5, 30 and 120 seconds. Then the app stops trying and shows the reason with "Try again".
- Files: `Director.kt`, `ModelPace.kt`, `Supervisor.kt` (new), `TriggerPolicy.kt`, `WhyNoPhoto.kt`, `EpicService.kt`, `EpicSession.kt`, `EpicSettings.kt`, `GemmaJudge.kt`, `GemmaService.kt`, `SceneAnalyzer.kt`, `HomeScreen.kt`, `LiveScreen.kt`, `StatusCard.kt`

### Stage 2: stop firing on ordinary scenes (`5a1e083`)

- People who only look at the camera reach at most 0.35, below every preset. Somebody must smile or laugh. A hug can still fire alone.
- In a group, somebody with closed eyes holds the smile back, for at most 3 seconds.
- After a photo, pets and groups do not fire again while the picture still looks the same. A new smile still can.
- Funny faces are off for new installations and after "Restore defaults", and marked experimental. An update keeps your choice.
- Files: `SceneSignals.kt`, `PeopleScorer.kt`, `PetScorer.kt`, `Director.kt`, `TriggerPolicy.kt`, `EpicSettings.kt`, `EpicService.kt`, `SettingsScreen.kt`, `SceneAnalyzer.kt`

### Stage 3: show what really happened (`36edf9b`)

- Picture, log line and result share one id.
- Photos shows the result, and two pictures: "When decided" and "When the Sony fired". You rate the second one if it exists. If there is no fresh picture, it says so.
- Pictures are saved even when the fingerprint model fails. They then teach nothing.
- Older pictures show "Result unknown".
- Files: `Photo.kt`, `Fresh.kt` (new), `PhotoStore.kt`, `PhotosScreen.kt`, `TriggerRecord.kt`, `CameraRemote.kt`, `SequencedCameraRemote.kt`, `EpicService.kt`, `EpicSession.kt`, `SceneAnalyzer.kt`

### Stage 4: better timing (`ed6aeb0`)

- "Focus in advance" on Home, off by default. It holds a half press with alpharemote's own `SHUTTER_HALF`, then goes straight to the full press.
- Every way out sends an explicit half-press release, because alpharemote's STOP does not release a plain half press.
- "Photos per moment": One (0 ms) or Burst (600 ms). Your own hold time is kept as "Custom".
- The log says how long focus was held. The Log screen shows the median time to the shutter with and without it.
- Files: `FocusKeeper.kt` (new), `SequencedCameraRemote.kt`, `CameraRemote.kt`, `AlphaRemotePort.kt`, `FakeRemotePort.kt`, `TriggerRecord.kt`, `Director.kt`, `EpicService.kt`, `EpicSession.kt`, `EpicSettings.kt`, `HomeScreen.kt`, `LogScreen.kt`, `SceneAnalyzer.kt`

### Stage 5: learn from missed moments (`9a15583`)

- "I wanted this" on Live and in the notification keeps pictures of the last 5 seconds. You choose the right one on Photos and it counts as liked. The Sony does not fire. The diagnostics show why the app did not.
- Optional reasons for a dislike. "Wrong timing" and "Just a bad picture" do not teach the taste comparison.
- Disliked pictures can no longer block a clear smile.
- With 50 or more ratings, Photos shows how often the taste score agrees with you.
- Files: `Recent.kt` (new), `Look.kt`, `Photo.kt`, `PhotoStore.kt`, `Director.kt`, `EpicService.kt`, `LiveScreen.kt`, `PhotosScreen.kt`

### Stage 6: remove what is not needed (`fb36ee1`)

See "Removed". Rarely used settings are now in a closed "Advanced" section. About 2,400 lines are gone.

### Stage 7: heat, battery and small fixes (`111d452`)

- The pose model runs only when a person or a face was seen, plus once per second.
- The fingerprint model runs only for Gemma, learning, a saved picture, or the comparison with the last shot.
- "Nice pose or view" adds to the normal Gemma question in one prompt.
- The trigger log and event log are excluded from Android backup and device transfer.
- The decisions are in `Director.kt`, without Android and with tests.
- Files: `ModelPlan.kt`, `Prompt.kt` (new), `Director.kt`, `SceneAnalyzer.kt`, `EpicService.kt`, `GemmaService.kt`, `GemmaJudge.kt`, `Supervisor.kt`, `Diagnostics.kt`, `backup_rules.xml`

### Finish (`c334e6c`)

Version 0.6.0 (600), README, texts, and a test that builds the camera notification and the manual remote's drawer. "Send diagnostics" now also has model times, results per second, age limit, Gemma restarts, results by type, shutter times with and without focus in advance, "I wanted this" moments with their signals, and the taste agreement. It has no pictures, and Bluetooth addresses are masked.

### Changes in alpharemote files

| File | Change |
| --- | --- |
| `CameraBroadcastReceiver.kt`, `CameraActionPicker.kt`, `CustomButtonRecyclerViewAdapter.kt`, `CameraActionIcon.kt` | Deleted |
| `CameraAction.kt` | Names, icons and key codes for the button editor removed. The button steps are unchanged, and a test pins those that Epic Shot uses |
| `AlphaRemoteService.kt` | Custom buttons and the switch for control by other apps removed |
| `NotificationUI.kt`, `notification_controls.xml` | Custom buttons removed. Camera status stays |
| `MainActivity.kt`, `CameraFragment.kt`, `SettingsFragment.kt`, `SettingsViewModel.kt`, `SettingsStore.kt` and their layouts | Custom buttons and their settings removed |
| `strings.xml` (English and German), `dimens.xml`, drawables | Unused entries removed, three help texts corrected |

The Bluetooth protocol code (`CameraBLE.kt`) was not changed, and no commands or UUIDs were added.

## Removed

- **Custom mix:** the mode, weight sliders, `EpicScorer`, the MOTION, BURST and OBJECT signals, `MotionDetector.kt`, `LumaGrid.kt` and their tests. The object model stays, because it finds pets and people. Phones on Custom mix move to the normal mode, and their other settings are kept.
- **Control by other apps** and **the custom button editor** with its notification buttons and key bindings.
- **Leftovers:** both example tests, the RecyclerView dependency and 46 resources. `FakeRemotePort.kt` is now in the test sources.

Kept: pairing, connecting, the manual remote, the help for pairing, the about page with the alpharemote credits and licence. Nothing had to be hidden, because no removal touched the Bluetooth protocol.

## Tests

### Unit tests

104 tests, 0 failures (93 in `epic-core`, 11 in `app`). They cover every "Done when" point that can be tested without a camera. The Sony in these tests is a pretend one.

### Emulator (Android 14, on this Mac)

| Check | Result |
| --- | --- |
| Model tests with photos of a person and a cat | 6 of 6 pass. Smiles are found down to a photo 150 pixels high |
| Camera notification and remote drawer can be built | 2 of 2 pass |
| Fresh installation | Starts, Funny face off, Dry run on |
| Update from 0.5.0 with Custom mix, a liked and a disliked picture | Pictures, ratings, settings and log kept. An old log line with MOTION loads |
| Update from 0.5.1 with a liked picture | Picture and rating kept |
| Smile trigger in Dry run | Fires, and again after 20 seconds while the smile lasts |
| Photos | Both pictures and "Dry run" shown |
| Settings with Advanced, pairing screen, help, about | Open |
| "I wanted this" | 10 small pictures kept, choosing one counts as liked |
| Gemma with the new question, on a view | YES after 4.8 s, one trigger, not repeated |
| Gemma's process killed during a session | Started again after 5 s, ready 6 s later |
| 10-minute session | Memory 344 MB at the start, 322 MB at the end, between 306 and 344 MB. No crash |

### Model time per picture, before and after stage 7

Same test pictures, 40 pictures each, Gemma off, nothing rated. Emulator on this Mac, so compare the rows and not the numbers with your phone.

| Picture | Before | After |
| --- | --- | --- |
| Nobody | 24 ms | 18 to 20 ms |
| One person | 33 to 36 ms | 32 to 33 ms |
| A cat | 28 to 30 ms | 19 to 21 ms |

With a person in view the saving is small, because the pose model is then needed. The fingerprint costs only about 4 ms here. The larger saving is while nobody is there.

### Real device

None for 0.6.0. The last real numbers are from your 0.4.0 session: 25 triggers, 19 photos, 6 without focus, a median of 1.1 seconds to the shutter.

## Not tested

- Anything with the Sony: Test shot, automatic shots, reconnecting, and both retry rules
- Focus in advance: whether the a7 III keeps the focus during a held half press, and whether photos come sooner
- Burst with continuous shooting, and how many photos 600 ms gives
- The camera notification and manual remote with a connected camera. Only their layouts were tested
- Speed, heat and battery on your phone, and Gemma on its graphics chip
- Real people: groups with closed eyes, hugs, funny faces. Only one portrait and one cat were used as pictures
- Whether Android's backup really leaves out the logs. The rules are in the app, but I did not run a backup

## Choices and differences

- **Dry run** has no real shutter moment. It saves a second picture 1.1 seconds later (your median) and labels it "When the Sony would fire".
- **Smile limit 0.6, not 0.5.** Half of a full smile is 0.5, which is still below the Normal limit of 0.55. A clear smile would then have been blocked, against the heading of that point.
- **Lost connection:** at most 3 tries per moment, so there is no endless loop.
- **"The scene changed"** needs 1 second of different pictures, or a pet that moved by more than a quarter of the frame.
- **Focus in advance:** if a half press finds no focus, it tries again after 2 seconds instead of 10.
- **Full press after a held half press:** alpharemote's "Trigger on focus" sends the half press again while it is already held. It is not released in between, but only the Sony can show whether it minds.
- **A person, for the pose model,** also means a face found by the face model. The pose model's own result does not count, because it sees a body in the cat.
- **After a photo,** the comparison for Gemma runs at most twice a second while the scene stays the same.
- **Just rated pictures** stay visible under "New" until you change the filter, so you can still add a reason.
- **Memory of 5 seconds** is one small picture every 450 ms.
- **"Restore defaults"** also turns Focus in advance off.
- **`EpicService.kt`** is 531 lines, longer than the 441 in 0.5.1, although the decisions moved out. It now connects more parts: focus, both pictures, "I wanted this".

## Known problems

- The time limits, 0.35, 0.6, 3 seconds and 600 ms are start values, not measured ones.
- Focus in advance uses more of the Sony's battery.
- Burst has no effect when the Sony is set to single shooting.
- "When the Sony fired" is the phone's nearest picture to the Bluetooth report, not to the exposure itself.
- Gemma needs about 4 GB of memory in the emulator. If the phone is short of memory, Android may end it, and the app then restarts it up to three times.
- In the emulator Gemma runs on the processor, because the graphics chip is not available there.

## My test

Checked against the screens of 0.6.0.

1. Install the APK over 0.5.0 or 0.5.1. Check that pictures and ratings are still there.
2. Set the Sony to autofocus AF-C and turn on Bluetooth Rmt Ctrl.
3. Turn Dry run off on Home (or press "Take real photos") and press Test shot.
4. Sit neutrally in front of the camera for 1 minute, with a second person if possible. Expect no photos from faces alone.
5. Smile 10 times with pauses of 15 seconds. Note how many photos were good.
6. Turn on Focus in advance on Home and repeat step 5. Compare the two times at the top of Log.
7. Set the Sony to continuous shooting, choose Burst under "Photos per moment", and repeat step 5.
8. Turn the Sony off and on during a session. Check that it fires again.
9. Press "I wanted this" on Live once after a moment the app missed, then choose the picture on Photos.
10. Let it run for 30 minutes with the screen off. Note heat and battery.
11. Press Send diagnostics on Home or Log, and send back that file together with `epic-shot-0.6.0-report.md`.
