plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

kotlin { jvmToolchain(21) }

application { mainClass = "de.kumpelfunk.server.MainKt" }

val ktor = "3.3.0"

dependencies {
    implementation(project(":core"))
    implementation("io.ktor:ktor-server-netty:$ktor")
    // Ktor bringt ein älteres Netty mit bekannten Lücken mit.
    implementation(platform("io.netty:netty-bom:4.2.22.Final"))
    implementation("io.ktor:ktor-server-websockets:$ktor")
    implementation("io.ktor:ktor-server-status-pages:$ktor")
    implementation("org.xerial:sqlite-jdbc:3.53.4.0")
    implementation("ch.qos.logback:logback-classic:1.5.38")
    testImplementation("io.ktor:ktor-server-test-host:$ktor")
    testImplementation("io.ktor:ktor-client-websockets:$ktor")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

// Schickt Testnachrichten vom PC: gradlew :server:sendTool --args="<Einladung> <Empfänger> <Text>"
tasks.register<JavaExec>("sendTool") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "de.kumpelfunk.server.SendToolKt"
    workingDir = rootDir
}

// Spielt jemand Unbekanntes am Test-Server: gradlew :server:strangerTool --args="<Einladung> <Empfänger> <Codedatei> <Textdatei>"
tasks.register<JavaExec>("strangerTool") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "de.kumpelfunk.server.StrangerToolKt"
    workingDir = rootDir
}
