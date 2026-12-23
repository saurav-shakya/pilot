# Pilot

An AI agent that operates your Android phone. You type or say a goal, and it reads the screen, taps, types and scrolls until the goal is done. It runs on the phone itself: no computer, no root.

Needs Android 11 or later and an API key for Claude, Gemini, OpenRouter, DeepSeek or any other provider with an OpenAI-style API.

## Install

1. Copy `pilot.apk` to the phone and open it to install.
2. Open Pilot and tap **Turn on Pilot in Accessibility**, then switch Pilot on.
   On Android 13 or later the switch may be greyed out for apps installed from a file. If so, open the phone's Settings > Apps > Pilot, tap the ⋮ menu, choose **Allow restricted settings**, and try again.
3. Back in Pilot, tap **Add your AI provider key**.
4. Type a goal and tap **Start**.

While it works, a small bar at the top shows what it is doing. Tap **Stop** there at any time.

`demoshop.apk` is a fake shop where nothing is real. It is a good first target: "Add brown rice to the cart in Demo Shop and place the order."

## Safety

- **It asks first.** Buttons that pay, send, post, delete, grant access and the like need your OK. This check is code, not a request to the model, and it also covers taps by position and submitting a message with the enter key. It matches **English labels only** (`RiskGate.kt`). For other languages and unlabelled icons, the model is told to ask, which is a weaker guarantee.
- **It won't type into password or PIN fields.** It asks you to do it.
- **It ignores its own settings**, so it can't read or change your key.
- **What leaves the phone:** during a task, the text on screen and screenshots go to the provider you chose, and nowhere else. Don't run it over anything you wouldn't want them to see. The key is stored encrypted on the phone.

It can still make mistakes. Watch it with accounts you care about.

## How it works

```
look (accessibility tree + screenshot) -> model picks tool calls -> check risk -> act -> wait for the screen to settle -> repeat
```

| File | Job |
|---|---|
| `core/Agent.kt` | The loop |
| `core/Tools.kt` | The prompt and the actions the model can take |
| `core/RiskGate.kt` | What needs your OK |
| `core/Llm.kt` | Claude and OpenAI-style APIs |
| `device/ScreenReader.kt` | Turns the screen into short numbered text |
| `device/AgentService.kt` | Screenshots, taps, typing, launching apps |
| `device/Overlay.kt` | The status bar and question cards |

`core` has no Android code, so it is tested on the computer.

It is quick because it taps by element number rather than guessing positions, does several actions per model call when it can, and moves on as soon as the screen stops changing instead of sleeping for a fixed time.

## Build and test

Needs JDK 17+ and the Android SDK (platform 35).

```bash
./gradlew :app:assembleRelease :demoshop:assembleRelease
```

```bash
./gradlew :app:testDebugUnitTest
```

The APKs land in `app/build/outputs/apk/release/` and `demoshop/build/outputs/apk/release/`. Release builds are signed with the debug key so they can be installed directly. Use your own key before giving the app to anyone.

### Test without a key

`tools/mock_model.py` plays a scripted model against Demo Shop. With a device or emulator connected, debug builds of both apps installed and Pilot switched on in Accessibility:

```bash
python3 tools/mock_model.py
```

In another terminal:

```bash
adb reverse tcp:8099 tcp:8099
```

```bash
adb shell am force-stop space.plany.demoshop
```

```bash
adb shell "am broadcast -n space.plany.pilot/.AdbReceiver -a space.plany.pilot.RUN --es provider CLAUDE --es url http://localhost:8099 --es model claude-opus-5-6 --es key test --es goal 'Order basmati rice'"
```

This overwrites the saved provider settings. The same command with a real address and key runs real goals from a script. It exists only in debug builds and only accepts commands from adb.

## Limits

- **Google Play:** its [accessibility policy](https://support.google.com/googleplay/android-developer/answer/10964491) prohibits apps that use this API to plan and act on their own, unless they are genuine accessibility tools. Plan on another way to distribute it.
- **Advanced Protection on Android 17** blocks accessibility access for apps like this one.
- **iPhone:** iOS does not let an app read or tap in other apps, so this can't be ported.
- Some apps, such as many banking apps, block screenshots. Pilot then relies on text alone. Games and other apps that draw their own screen give no text, so it relies on the screenshot.
