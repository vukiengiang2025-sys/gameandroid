plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "com.example.tests.benchmark"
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
  implementation(project(":core:simulation"))
  implementation(project(":core:audio"))
  implementation(project(":core:rendering"))
  implementation(project(":features"))
  testImplementation(libs.junit)
}

afterEvaluate {
  if (tasks.findByName("test") == null) {
    tasks.register("test") {
      dependsOn("testDebugUnitTest")
    }
  }
}
