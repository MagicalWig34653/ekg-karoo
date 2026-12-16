plugins { id("com.android.application") }

android {
    namespace = "de.ekgkaroo"
    compileSdk = 35
    defaultConfig {
        applicationId = "de.ekgkaroo"
        minSdk = 30
        targetSdk = 31 // Karoo 3: Android 12
        // bei jeder Version hochzählen: der Karoo und die App vergleichen diese Zahl
        versionCode = 2
        versionName = "0.2"
        // Adresse der manifest.json; leer, bis Lino eine öffentliche Ablage freigibt (-Pekg.manifestUrl=https://…)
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
    implementation("io.hammerhead:karoo-ext:1.1.10")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation(kotlin("test"))
}
