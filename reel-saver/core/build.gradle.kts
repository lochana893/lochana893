plugins { id("org.jetbrains.kotlin.jvm") }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // Android ships org.json, so the app must not bundle a second copy.
    compileOnly("org.json:json:20250517")
    testImplementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Desktop Java drops the Sec-Fetch-* headers that Android sends and Facebook expects.
    systemProperty("sun.net.http.allowRestrictedHeaders", "true")
    testLogging { events("passed", "skipped", "failed"); showStandardStreams = true }
}
