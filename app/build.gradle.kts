plugins { id("com.android.application") }

android {
    namespace = "de.ekgkaroo"
    compileSdk = 35
    defaultConfig {
        applicationId = "de.ekgkaroo"
        minSdk = 30
        targetSdk = 31 // Karoo 3: Android 12
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { disable += "ExpiredTargetSdkVersion" }
}

dependencies {
    implementation(project(":core"))
    implementation("io.hammerhead:karoo-ext:1.1.10")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation(kotlin("test"))
}
