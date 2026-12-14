# Context

Read this first if you're picking up work on this repo, as a person or an agent.

## Why this repo exists

OptiKPI already sends push notifications to players, and they work: the **OptiKPI casino app**
shows them, opens their links and reports impressions and clicks today. That app is the reference
implementation. Its push code was written into the app itself, so every operator who wanted
OptiKPI pushes had to rebuild the same thing.

These SDKs package that behaviour so an operator's app only integrates the SDK: draw the push,
open its target, report impression and click, and hand the FCM token to the operator's server.
When an SDK and the casino app disagree on how a push should look or behave, the casino app is
right unless OptiKPI says otherwise.

The casino app is [`gamingcrafts/optikpi_casino_app`](https://github.com/gamingcrafts/optikpi_casino_app)
(private). Once the SDKs are released, the casino app moves onto them, in a pull request on its
own repo.

## The pattern these SDKs follow

The **pop-up (in-app message) SDK**, [`gamingcrafts/optikpi-inapp-sdk`](https://github.com/gamingcrafts/optikpi-inapp-sdk),
is already in customers' apps. This repo copies its shape on purpose:

- one shared contract (`contract/`) plus fixtures that every SDK's tests run;
- one folder per platform, each versioned and tagged on its own (`{platform}-v{version}`) and
  pinned by apps to that tag, with nothing published to package registries;
- the same Flutter version and lint rules, a `debug` switch and a `showTest` helper in every SDK.

## Where the pieces are

| | |
|---|---|
| `contract/push-payload.md` | What OptiKPI sends and what every SDK reads, including the tracking call. Change it before any SDK. |
| `contract/fixtures/payload-cases.json` | The cases every SDK's tests run. A behaviour change starts here. |
| `js/`, `java-android/`, `flutter/`, `react-native/` | The SDKs. Each has a README for integrators and a CHANGELOG. |
| `ios-notification-service/` | Swift source an iOS app adds as a Notification Service Extension, for pushes iOS draws itself. |

## Decisions to confirm with OptiKPI

- **Push style fields.** Every SDK reads the names OptiKPI's review says its sender already uses:
  `notification_type` (`timer`, `progress_bar`), `timer_end_at`, `dismiss_on_expire`,
  `progress_current`, `progress_max`. The earlier names (`style`, `timerEndsAt`, `progressValue`,
  `progressMax`) still work. The exact formats weren't checked against the casino app's
  RichPushPayloadParser.kt (not reachable from here): `timer_end_at` is read as epoch seconds,
  epoch milliseconds or ISO 8601 with an offset. `timer_format` and `progress_direction` aren't
  used yet, until OptiKPI says what they mean. Carousel, banner overlay and `timerLabel` are
  still the SDK's proposal.
- **Only OptiKPI's pushes.** Every SDK acts only on pushes with a tracking id or `optikpiKey`,
  and takes over none of the app's handlers unless asked (see each README).
- **Data-only pushes to Android, `notification` + `mutable-content` to iOS.** Only a push the SDK
  draws gets buttons, styles and an impression on arrival; see each SDK's "What draws what".

## Known limits

- **Android pushes the OS draws** (a push with a `notification` block, app in the background)
  report their impression only when tapped, and show no buttons or styles.
- **Web: a visible tab that hasn't loaded the page SDK** (`listenForNotificationClicks`). Firebase
  hands a foreground push to the page, so if that page doesn't run the SDK the push isn't shown.
  Load the page SDK on every page of the site.
- **The root `optikpi-push-sdk.js` and `optikpi-service-worker.js` are gone.** Sites that load
  them straight from this repo (the old web push SDK) break when they update; they move to `js/` as
  in [`js/README.md`](js/README.md).
- **iOS buttons** aren't drawn by the Flutter and React Native SDKs (iOS needs notification
  categories registered ahead of time).
- **CI hasn't run on PR #21 yet**, so the Android library has only been compiled and tested here
  against stubs.
- **iOS extension:** a failed impression report isn't retried, and the tracking headers come
  from its Info.plist, fixed at build time.
- **Not run on a device yet.** The Java Android library, the Flutter and React Native native
  parts and the iOS extension were written and unit-tested without an Android SDK, a Swift
  toolchain or a device. CI builds the Android library; the rest needs a device check before
  release.
