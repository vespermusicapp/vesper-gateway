plugins {
    kotlin("jvm") version "2.4.20"
    application
}
repositories { mavenCentral() }
dependencies {
    implementation("io.javalin:javalin:6.7.0")
    implementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
kotlin.sourceSets.main { kotlin.srcDir("../app/src/main/java/in/nishantapps/vesper/integration/mcp/protocol") }
kotlin.sourceSets.test { kotlin.srcDir("../app/src/main/java/in/nishantapps/vesper/integration/mcp/server") }
application { mainClass.set("GatewayKt") }
