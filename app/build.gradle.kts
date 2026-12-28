plugins { id("com.android.application") }

android {
    namespace = "de.ekgkaroo"
    compileSdk = 35
    defaultConfig {
        applicationId = "de.ekgkaroo"
        minSdk = 30
        targetSdk = 31 // Karoo 3: Android 12
        // increase with every version: the Karoo and the app itself compare this number
        versionCode = 10
        versionName = "0.10"
        // where to look for a newer version (tools/release.sh sets it); empty = this build never goes online
        val manifestUrl = providers.gradleProperty("ekg.manifestUrl").getOrElse("")
        manifestPlaceholders["manifestUrl"] = manifestUrl
        buildConfigField("String", "MANIFEST_URL", "\"$manifestUrl\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { disable += "ExpiredTargetSdkVersion" }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":transfer"))
    implementation("io.hammerhead:karoo-ext:1.1.10")
    implementation("com.google.zxing:core:3.5.3") // draws the QR code
    testImplementation(kotlin("test-junit"))
    androidTestImplementation(testFixtures(project(":transfer")))
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation(kotlin("test"))
}
