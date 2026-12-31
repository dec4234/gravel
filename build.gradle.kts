// The build of the Gravel mod for one Minecraft version. Stonecutter applies this script once for each version in
// settings.gradle.kts (as the projects :1.21.1, :26.3 and so on). The version settings are in
// stonecutter.properties.toml.
plugins {
    // Applies the remapping Loom before 26.1 and the plain Loom on 26.1+
    id("dev.kikugie.loom-back-compat")
    `maven-publish`
}

val mcVersion: String = sc.current.version
// Temporary 26.4 port pending https://github.com/cabaletta/baritone/pull/5199
val baritoneOwner = if (mcVersion == "26.4") "MMZaini" else "cabaletta"
/** Null if Baritone does not support this Minecraft version yet. Then the path tools only give an error. */
val baritoneVersion: String? = sc.properties.getOrNull("deps.baritone")
val obfuscated: Boolean = sc.current.parsed < "26"
val requiredJava: JavaVersion = if (sc.current.parsed >= "26.1") JavaVersion.VERSION_25 else JavaVersion.VERSION_21
/** The client game test API is in Fabric API since 1.21.4. */
val hasClientGameTests: Boolean = sc.current.parsed >= "1.21.4"

group = sc.properties["mod.group"]
version = "${sc.properties["mod.version"]}+$mcVersion"
base.archivesName = sc.properties["mod.id"]

// For the `//? if baritone {` conditions in the code
stonecutter {
    constants["baritone"] = baritoneVersion != null
}

repositories {
    // Baritone has no Maven repository, so get the API jar from its GitHub release.
    ivy {
        name = "Baritone GitHub releases"
        url = uri("https://github.com/")
        patternLayout {
            artifact("[organisation]/[module]/releases/download/v[revision]/[module]-api-fabric-[revision].[ext]")
        }
        metadataSources { artifact() }
        content { includeModule(baritoneOwner, "baritone") }
    }
}

loom {
    splitEnvironmentSourceSets()

    mods {
        register("gravel") {
            sourceSet(sourceSets["main"])
            sourceSet(sourceSets["client"])
        }
    }

    runs {
        named("client") {
            // The vcs version (26.3) keeps the game folder in <root>/run. The other versions use versions/<v>/run,
            // because a world from a newer version does not open in an older one.
            if (mcVersion == "26.3") {
                runDir(rootProject.file("run").relativeTo(projectDir).invariantSeparatorsPath)
            }
            // Used by the Gravel MCP server: `gradlew :<version>:runClient -PquickPlayWorld=<world name>`
            // opens that singleplayer world directly after the game starts.
            val quickPlayWorld = providers.gradleProperty("quickPlayWorld")
            if (quickPlayWorld.isPresent && quickPlayWorld.get().isNotBlank()) {
                programArgs("--quickPlaySingleplayer", quickPlayWorld.get())
            }
            // `-PquickPlayServer=<address>` joins that server directly after the game starts.
            val quickPlayServer = providers.gradleProperty("quickPlayServer")
            if (quickPlayServer.isPresent && quickPlayServer.get().isNotBlank()) {
                programArgs("--quickPlayMultiplayer", quickPlayServer.get())
            }
            // `-Pmusic=true` lets the game play music. Gravel turns music off by default.
            val music = providers.gradleProperty("music")
            if (music.isPresent) {
                property("gravel.music", music.get())
            }
        }
    }
}

// Client game tests: src/gametest. Run with `gradlew :<version>:runClientGameTest`.
// This opens a real game window, joins a world and drives the mod through its HTTP bridge.
if (hasClientGameTests) {
    fabricApi {
        configureTests {
            createSourceSet = true
            modId = "gravel-gametest"
            enableGameTests = false
            enableClientGameTests = true
            eula = true
        }
    }

    loom {
        runs {
            named("clientGameTest") {
                // Do not clash with a dev client (runClient) that already uses the default bridge port.
                property("gravel.bridge.port", "25598")
            }
        }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$mcVersion")
    // Mojang names on obfuscated versions. 26.1+ has no obfuscation.
    loomx.applyMojangMappings()

    // `mod...` configurations also work on 26.1+: loom-back-compat makes them aliases.
    modImplementation("net.fabricmc:fabric-loader:${sc.properties["deps.fabric_loader"]}")
    modImplementation("net.fabricmc.fabric-api:fabric-api:${sc.properties["deps.fabric_api"]}")

    // Baritone (pathfinding) is optional at runtime: put the same jar in run/mods to use the path tools.
    // Gravel only compiles against its API and does not bundle it (Baritone is LGPL-3.0).
    // The jar uses intermediary names, so it must be remapped on obfuscated versions.
    if (baritoneVersion != null) {
        val baritone = "$baritoneOwner:baritone:$baritoneVersion"
        add(if (obfuscated) "modClientCompileOnly" else "clientCompileOnly", baritone)
        if (mcVersion == "26.4") {
            add("gametestRuntimeOnly", baritone)
        }
    }

    // Unit tests. fabric-loader-junit runs tests inside a Fabric Loader environment,
    // so Minecraft classes (and mixins) can load.
    testImplementation("net.fabricmc:fabric-loader-junit:${sc.properties["deps.fabric_loader"]}")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// BaritoneActions is the only class that uses the Baritone API.
if (baritoneVersion == null) {
    sourceSets.named("client") {
        java.exclude("**/BaritoneActions.java")
    }
}

// Let the tests see the client source set (the bridge code lives there).
sourceSets {
    named("test") {
        compileClasspath += sourceSets["client"].compileClasspath + sourceSets["client"].output
        runtimeClasspath += sourceSets["client"].runtimeClasspath + sourceSets["client"].output
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

tasks.withType<ProcessResources>().configureEach {
    val props = mapOf(
        "version" to version.toString(),
        "minecraft" to sc.properties["mod.mc_compat"],
        "java" to requiredJava.majorVersion,
    )
    inputs.properties(props)
    filesMatching("fabric.mod.json") { expand(props) }
    filesMatching("*.mixins.json") { expand(props) }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = requiredJava.majorVersion.toInt()
}

java {
    // Loom will automatically attach sourcesJar to a RemapSourcesJar task and to the "build" task
    // if it is present.
    withSourcesJar()

    sourceCompatibility = requiredJava
    targetCompatibility = requiredJava

    // Compile and run each version with the Java that its Minecraft version needs.
    toolchain {
        languageVersion = JavaLanguageVersion.of(requiredJava.majorVersion)
    }
}

tasks.named<Jar>("jar") {
    val projectName = sc.properties["mod.id"]
    inputs.property("projectName", projectName)

    from(rootProject.file("LICENSE")) {
        rename { "${it}_$projectName" }
    }
}

// Copies the mod jar of this version to <root>/build/libs, where the Gravel MCP server finds it.
tasks.register<Copy>("buildAndCollect") {
    group = "build"
    description = "Builds the mod jar and copies it to <root>/build/libs/"
    from(loomx.modJar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("libs"))
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
        }
    }
}
