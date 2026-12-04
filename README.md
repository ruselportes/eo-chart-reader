# Chart Reader

An Android app that floats a small panel over the ExpertOption app. Once a second it reads the candles on the screen and keeps a running track record of three simple trading rules. It compares each rule with the win rate you need to break even.

Everything runs on the phone. No screenshots, prices or results are sent anywhere.

> **Not financial advice.** In fixed-time trading the broker takes the other side of every trade, and a win pays less than a loss costs. At a 90% payout you must win **52.6%** of trades just to break even. Most rules never beat that. This app exists to show you whether one does, honestly. It is not a signal service.

## What it does

- **Reads the chart.** It finds the green and red candle bodies on screen, works out their spacing, and reads each candle's color and close. A candle it can't see clearly is marked unknown and skipped; it never guesses. It handles zooming in and out, and ignores screens that are not a chart.
- **Builds a history.** Readings from one second to the next are matched up, so the record grows as the chart moves. If you switch asset or scroll back, it notices and starts a fresh record.
- **Scores three rules.** Each rule decides at the close of a finished candle and settles one trade length later. Only one trade per rule is open at a time.

  | Rule | Calls |
  |---|---|
  | Follow last | the same direction as the last candle |
  | Fade last | the opposite direction to the last candle |
  | Fade 3-streak | the opposite direction after three candles of one color |

- **Judges honestly.**
  - Under 30 trades, a rule shows *too few trades*.
  - A rule only shows *beating break-even so far* if an exact binomial test puts the result below 1% chance at the break-even rate. That bar is corrected for testing three rules at once.
  - Equal closes count as ties: your stake comes back, and the trade counts as neither a win nor a loss.

## Using it

1. Install the APK (see **Building** below) and open **Chart Reader**.
2. Tap **Open setting** and allow *Display over other apps*.
3. Match ExpertOption's settings: candle length (default 5 s), trade length (default 30 s) and payout (default 90%).
4. Tap **Start reader**. When Android asks to share your screen, choose the entire screen or ExpertOption. Then switch to ExpertOption.

To control the floating panel:
- **Tap** it to shrink or expand it.
- **Drag** it to move it.
- **Long-press** it to restart the record.

Stop the reader from the app or from the notification.

## How accurate is the reading?

The reader was tested on ExpertOption screenshots from a 1080×2400 phone:

| Screen | Result |
|---|---|
| EUR/USD, normal zoom | 19 of 20 candles correct, 1 unknown (hidden under avatars) |
| Coffee (OTC) | 23 of 27 correct, 4 unknown |
| EUR/USD, zoomed out | 48 candles read, 6 unknown; checked by eye, not scored candle by candle |
| EUR/USD, zoomed far in | refused: too few candles to read |
| Asset list | correctly ignored as not a chart |

Wherever results were checked against the real colors, none were read as the wrong color. The things that hide candles are:
- the profile bubbles of other traders' bets;
- your own open-trade lines;
- the floating panel itself. Move it off the newest candles.

## Limits

- **Android only.** The app needs screen capture and the *Display over other apps* permission.
- **No Expo Go.** The reader uses custom native code, so it runs only in the built APK.
- **No access to ExpertOption.** The app reads pixels, not ExpertOption's data. It can't see the asset name or exact prices, so trades are scored on the candles' screen positions.
- **Weak rules.** The three rules are deliberately simple. A short good run proves nothing; check the trade count and the verdict.
- **New for every session.** The record is kept only while the reader is running.

## Building

The app is built in the cloud with [EAS Build](https://docs.expo.dev/build/introduction/); no Android Studio is needed. You need an Expo account and Node.js. Node 22 or later is recommended, because EAS CLI is dropping Node 20.

```sh
npm install
npx eas-cli@latest login
npx eas-cli@latest build -p android --profile preview
```

The build ends with a link and a QR code for the APK.

### Over-the-air updates

Changes to the app's screens and text (JavaScript) can be pushed straight to installed copies:

```sh
npx eas-cli@latest update --channel preview -m "what changed"
```

Then tap **Check for update** in the app.

Changes to the native chart reader (`modules/chart-reader/android`) **need a new APK**. Updates only carry JavaScript. If a change alters the native code, also raise `version` in `app.json`, so old installs don't receive JavaScript they can't run.

### Checks

```sh
npx tsc --noEmit
npx expo-doctor
```

## Project layout

```
App.tsx                         Settings, start/stop, live track record, update check
app.json, eas.json              Expo and EAS config (APK on the "preview" channel)
modules/chart-reader/
  src/ChartReaderModule.ts      JavaScript bindings and types
  android/src/main/
    AndroidManifest.xml         Permissions and the foreground service
    java/expo/modules/chartreader/
      ChartReaderModule.kt      Overlay permission, screen-capture consent, start/stop
      CaptureService.kt         Foreground service: capture once a second, floating panel
      Detector.kt               Finds candles: colors, spacing, body positions
      Tracker.kt                Joins readings into a history; scores the rules; binomial test
```
