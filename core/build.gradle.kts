plugins {
    kotlin("multiplatform")
}

kotlin {
    jvm { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    // die iPhone-App (ios/) bindet denselben Kern als statisches Framework ein
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework { baseName = "EkgCore"; isStatic = true }
    }
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    sourceSets {
        // Android bringt org.json selbst mit
        jvmMain.dependencies { compileOnly("org.json:json:20240303") }
        jvmTest.dependencies {
            implementation("org.json:json:20240303")
            implementation(kotlin("test"))
        }
    }
}

tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
    // Absturztest startet ein Kind-JVM mit demselben Klassenpfad
    doFirst { systemProperty("ekg.classpath", classpath.asPath) }
}

tasks.register("test") { dependsOn("jvmTest") }
