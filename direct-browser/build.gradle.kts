plugins {
    id("com.android.application") version "9.1.1"
}

android {
    namespace = "com.terminaldetector.zephyr.direct"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.terminaldetector.zephyr.direct"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
