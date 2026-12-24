plugins {
    kotlin("jvm")
    `java-test-fixtures` // the phone's side, for the tests here, in the emulator and of the iPhone app
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    // Android ships org.json itself
    compileOnly("org.json:json:20240303")
    testFixturesCompileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }

// the tests of the iPhone app start DemoKaroo with plain `java -cp`
tasks.register("demoClasspath") {
    val classpath = sourceSets.test.get().runtimeClasspath
    dependsOn(classpath)
    doLast { println(classpath.asPath) }
}
