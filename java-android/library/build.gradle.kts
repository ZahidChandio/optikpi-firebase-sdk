plugins {
  id("com.android.library")
}

// OptiKPI push, Java Android: see ../README.md
android {
  namespace = "com.optikpi.push"
  compileSdk = 35

  defaultConfig {
    minSdk = 24
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  implementation("androidx.core:core:1.13.1")
  implementation("com.google.firebase:firebase-messaging:24.1.0")

  testImplementation("junit:junit:4.13.2")
  // android.jar's org.json is a stub in local unit tests.
  testImplementation("org.json:json:20240303")
}
