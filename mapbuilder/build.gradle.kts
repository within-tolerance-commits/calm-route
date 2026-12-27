import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

application {
    mainClass.set("calmroute.mapbuilder.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx10g")
}

dependencies {
    implementation(project(":router"))
    testImplementation(kotlin("test-junit"))
}
