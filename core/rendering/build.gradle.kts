plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.example.core.rendering"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 26
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  implementation(project(":core:physics"))
  implementation(libs.androidx.core.ktx)
  testImplementation(libs.junit)
}
