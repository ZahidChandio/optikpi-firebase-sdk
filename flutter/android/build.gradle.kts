group = "com.optikpi.push.flutter"
version = "0.1.0"

plugins {
    id("com.android.library")
}

// Carousel and banner overlay on Android (../../android-rich, shared with the Java and React
// Native SDKs). Its code uses com.optikpi.push.R, hence this namespace.
android {
    namespace = "com.optikpi.push"
    // flutter_local_notifications needs 37 or later.
    compileSdk = maxOf(flutter.compileSdkVersion, 37)

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].java.srcDir("../../android-rich/src/main/java")
    sourceSets["main"].res.srcDir("../../android-rich/src/main/res")
}
