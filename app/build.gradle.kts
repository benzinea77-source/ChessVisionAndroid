plugins { id("com.android.application") }

android {
    namespace = "com.chessvision"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.chessvision"
        minSdk = 23
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.0"
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
