# android-rich

Carousel and banner-overlay pushes on Android (`RichPush`, `SlideReceiver`, their layouts and
drawables), shared by the Java, Flutter and React Native SDKs. It isn't a module of its own: each
SDK compiles these sources and resources into its Android library, whose namespace must be
`com.optikpi.push` (the code uses `com.optikpi.push.R`), and registers `SlideReceiver` in its
manifest.

The SDK's notification library posts the push as usual; `RichPush.decorate` then posts the same
notification again with the carousel or overlay as its expanded view, so taps, buttons and reports
stay with the SDK.

The React Native package looks for it at `../android-rich` (this repo) or inside the package
(`android-rich/`): an app that vendors the package copies this folder into it.
