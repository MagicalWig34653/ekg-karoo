plugins {
    kotlin("multiplatform")
}

kotlin {
    jvm { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    // the iPhone app (repo MagicalWig34653/ekg-ios, which includes this repo as a submodule) links this core as a static framework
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
