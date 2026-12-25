plugins {
    kotlin("jvm") version "2.4.20"
    application
}
repositories { mavenCentral() }
dependencies {
    implementation("io.javalin:javalin:6.7.0")
    implementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
}
kotlin { jvmToolchain(21) }
application { mainClass.set("GatewayKt") }

