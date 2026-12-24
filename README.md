# Pilot

Say what you want done, in your own language, and Pilot does it on your Android phone. It reads the screen, taps, types and scrolls until the job is finished, asks out loud before anything risky, and tells you the result in the language you spoke. It runs on the phone itself: no computer, no root.

> You: "Demo Shop से एक शहद और एक green tea order करो"
> Pilot fills the cart, asks you to type your PIN into the app, asks before pressing **ऑर्डर करें**, then says what it ordered and the total.

Needs Android 11 or later and a [Sarvam API key](https://indus.sarvam.ai). Claude, Gemini, OpenRouter, DeepSeek and other OpenAI-style providers also work, without the voice and Indian-language features below.

## Built with Sarvam

| Product | What it does here | Code |
|---|---|---|
| **Saaras** (`saaras:v4`) | Hears the goal and spoken replies, and detects the language | `Sarvam.transcribe` |
| **Sarvam 105B** (`sarvam-105b`) | Reads the screen and decides each step, using tool calling | `ChatCompletionsLlm` |
| **Bulbul** (`bulbul:v4-flash`) | Speaks questions and results in the user's language | `Sarvam.speak` |
| **Prism** (`sarvam-prism`) | Decides whether a button such as "भुगतान करें" needs the user's OK | `Sarvam.isRisky` |
| **Mayura** (`mayura:v1`) | Translates Pilot's own confirmation questions before they are spoken | `Sarvam.translate` |

Prism's check was measured on buttons in ten Indian languages. On 42 labels that were not used to choose its wording, it caught 19 of 20 risky buttons and let all 22 safe ones through. The one it missed was "recharge", which is now also matched in code. Run it yourself with `SARVAM_API_KEY` set:

```bash
python3 tools/judge_check.py
```

**Sarvam Year-End Hackathon:** the basic agent (reading the screen, tapping, the English safety check) was written on 23 December 2026, before kickoff. Everything in the table above was added during the event.

## Install

1. Install `pilot.apk`. In India and some other countries, Google Play Protect blocks apps with accessibility access when they are opened from a browser, chat or file manager, so install it from a computer with USB debugging on: `adb install pilot.apk`.
2. Open Pilot and tap **Turn on Pilot in Accessibility**, then switch Pilot on.
   On Android 13 or later the switch may be greyed out for apps installed from a file. If so, open the phone's Settings > Apps > Pilot, tap the ⋮ menu, choose **Allow restricted settings**, and try again.
3. Back in Pilot, tap **Add your AI provider key** and paste your Sarvam key.
4. Tap **Speak** and say what you want, or type it and tap **Start**. Spoken goals start straight away and get spoken replies; typed ones stay silent.

While it works, a small bar at the top shows what it is doing. Tap **Stop** there at any time.

`demoshop.apk` is a fake shop where nothing is real. It is a good first target: "Add brown rice to the cart in Demo Shop and place the order." Its first button switches it to Hindi.

## Safety

- **It asks first.** Buttons that pay, send, post, delete, grant access and the like need your OK. This check is code, not a request to the model, and it also covers taps by position and submitting a message with the enter key. English labels are matched on the phone (`RiskGate.kt`); labels in other scripts go to Sarvam Prism, and if Prism can't be reached, Pilot asks you. It is good but not perfect. With other providers, only English labels are checked in code, and for the rest the model is told to ask, which is a weaker guarantee.
- **You confirm by tapping, never by voice**, so nothing overheard can approve a payment.
- **It never takes your PIN or password.** It won't type into those fields, and while one is on screen its question card has no reply box or microphone.
- **It ignores its own settings**, so it can't read or change your key.
- **What leaves the phone:** during a task, the text on screen, what you say after tapping Speak, and screenshots (off for Sarvam) go to the provider you chose, and nowhere else. Don't run it over anything you wouldn't want them to see. The key is stored encrypted on the phone.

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
| `core/Sarvam.kt` | Speech, translation and the risky-button check |
| `core/Llm.kt` | The chat models: Sarvam, Claude and OpenAI-style APIs |
| `device/ScreenReader.kt` | Turns the screen into short numbered text |
| `device/AgentService.kt` | Screenshots, taps, typing, launching apps |
| `device/Voice.kt` | Microphone and speaker |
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
