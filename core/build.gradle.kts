plugins {
    kotlin("jvm")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    // Android bringt org.json selbst mit
    compileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // Absturztest startet ein Kind-JVM mit demselben Klassenpfad
    systemProperty("ekg.classpath", sourceSets.test.get().runtimeClasspath.asPath)
}
