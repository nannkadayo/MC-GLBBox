plugins {
    java
}

group = "dev.glbbox"
// Version comes from -PreleaseVersion=x.y.z (or env GLBBOX_VERSION); a leading "v" is dropped.
version = ((findProperty("releaseVersion") as String?) ?: System.getenv("GLBBOX_VERSION") ?: "0.0.0-dev").removePrefix("v")

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    // Paper API (Gson is provided by the server at runtime)
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    // Netty is provided by the server at runtime (used by the packet-arrival tap)
    compileOnly("io.netty:netty-transport:4.2.16.Final")

    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Paper 26.x requires Java 25, so the plugin targets 25 as well.
java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED") // the GPU backend calls OpenCL through the foreign-function API
    systemProperty("glbbox.outDir", System.getProperty("glbbox.outDir") ?: layout.buildDirectory.dir("render-out").get().asFile.absolutePath)
    systemProperty("glbbox.glb", System.getProperty("glbbox.glb") ?: "")
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}

// Standalone render harness: ./gradlew renderDemo -Pglb=path/to/model.glb -Pout=dir
tasks.register<JavaExec>("renderDemo") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.glbbox.RenderHarness")
    args = listOf(
        (project.findProperty("glb") ?: "").toString(),
        (project.findProperty("out") ?: layout.buildDirectory.dir("render-out").get().asFile.absolutePath).toString(),
        (project.findProperty("times") ?: "").toString()
    )
}

// What a player sees through the map window: ./gradlew viewSim -Pglb=model.glb -Pout=dir -Pbox=6 -Pdist="6 3 1.5"
tasks.register<JavaExec>("viewSim") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.glbbox.ViewSim")
    args = listOf(
        (project.findProperty("glb") ?: "").toString(),
        (project.findProperty("out") ?: layout.buildDirectory.dir("view-sim").get().asFile.absolutePath).toString(),
        (project.findProperty("box") ?: "6").toString(),
        (project.findProperty("fov") ?: "70").toString(),
        (project.findProperty("sw") ?: "540").toString(),
        (project.findProperty("sh") ?: "960").toString()
    ) + (project.findProperty("dist") ?: "6 3 1.5").toString().split(" ")
}
