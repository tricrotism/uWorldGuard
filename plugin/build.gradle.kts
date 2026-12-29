plugins {
    id("java-library")
    alias(libs.plugins.run.paper)
    alias(libs.plugins.shadow)
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-releases/")
    maven("https://maven.enginehub.org/repo/")
    maven("https://repo.extendedclip.com/releases/")
    // InvUI PacketEvents fork. GitHub Packages refuses anonymous reads, so builds need
    // gpr.username / gpr.password (a read:packages token) in ~/.gradle/gradle.properties.
    maven("https://maven.pkg.github.com/AhmadNasser04/InvUI-PacketEvents") {
        credentials {
            username = providers.gradleProperty("gpr.username").get()
            password = providers.gradleProperty("gpr.password").get()
        }
        content { includeGroup("xyz.xenondevs.invui") }
    }
    // UniverseSpigot API, which is not published anywhere public. Build it into the local repository
    // `gradlew applyAllPatches :universespigot-api:publishToMavenLocal`.
    mavenLocal {
        content { includeGroup("com.universeprojects") }
    }
}

// The UniverseSpigot backend compiles against that server's API, which is a whole paper-api fork on
// another Minecraft version, so it gets its own source set rather than sharing main's classpath. Main
// reaches it by reflection only after detecting UniverseSpigot, so no uSpigot type loads elsewhere.
val universe: SourceSet = sourceSets.create("universe")

dependencies {
    // Paper API only (no NMS).
    compileOnly(libs.paper.api)

    // Our own API — compiled against and bundled into the plugin jar (see the jar task).
    implementation(project(":api"))

    implementation(project(":wg-compat"))

    implementation(libs.bstats.bukkit)

    // PacketEvents — provided by the server plugin at runtime. Required: InvUI's menus run on it.
    compileOnly(libs.packetevents.spigot)

    // PlaceholderAPI — optional at runtime; placeholder expansion is skipped when absent.
    compileOnly(libs.placeholderapi)

    // InvUI (PacketEvents fork) - shaded and relocated, since its repository needs a token to read.
    implementation(libs.invui)

    // WorldEdit — optional at runtime; selection falls back to the built-in wand when absent.
    // Transitives are excluded: only the API classes are needed to compile, and fastutil/gson
    // are provided by the server (and conflict with Paper's strict versions otherwise).
    compileOnly(libs.worldedit.bukkit) { isTransitive = false }
    compileOnly(libs.worldedit.core) { isTransitive = false }
    // The WorldGuard shim's regions carry WorldEdit vectors, so its tests need the core classes.
    testImplementation(libs.worldedit.core) { isTransitive = false }
    testImplementation(libs.worldedit.libs) { isTransitive = false }
    testImplementation(libs.worldedit.bukkit) { isTransitive = false }

    "universeCompileOnly"(libs.universespigot.api)
    "universeCompileOnly"(project(":api"))
    "universeCompileOnly"(sourceSets.main.get().output)

    // MockBukkit runs the tests against a mock server, so listeners and services are exercised
    // without a Paper process. Its artifact id is pinned to the API version we compile against.
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockbukkit)
    testImplementation(libs.paper.api)
    testImplementation(libs.packetevents.spigot)
    // PacketEvents fills its registries through real buffers. The server provides Netty at runtime.
    testRuntimeOnly(libs.netty.buffer)
    testRuntimeOnly(libs.junit.platform.launcher)
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    // Reads the result files, so the totals also print when Gradle reused an earlier run.
    val testSummary = register("testSummary") {
        val results = layout.buildDirectory.dir("test-results/test")
        doLast {
            val totals = sortedMapOf("errors" to 0, "failures" to 0, "skipped" to 0, "tests" to 0)
            val count = Regex(" (tests|skipped|failures|errors)=\"(\\d+)\"")
            results.get().asFile.listFiles { file -> file.extension == "xml" }.orEmpty().forEach { file ->
                val suite = file.useLines { lines -> lines.first { "<testsuite " in it } }
                count.findAll(suite).forEach { totals.merge(it.groupValues[1], it.groupValues[2].toInt(), Int::plus) }
            }
            println("Tests: ${totals["tests"]} run, ${totals["failures"]!! + totals["errors"]!!} failed, ${totals["skipped"]} skipped")
        }
    }

    test {
        useJUnitPlatform()
        maxParallelForks = 2
        finalizedBy(testSummary)
    }

    // Tells Paper the classes need no remapping.
    withType<Jar>().configureEach {
        manifest.attributes("paperweight-mappings-namespace" to "mojang")
    }

    // Bundle the API module's classes into the plugin jar so dependent plugins resolve
    // them at runtime from uWorldGuard's classloader.
    named<Jar>("jar") {
        dependsOn(":api:jar", ":wg-compat:jar")
        from(project(":api").sourceSets["main"].output)
        from(project(":wg-compat").sourceSets["main"].output)
        from(universe.output)
    }

    shadowJar {
        archiveBaseName.set("uWorldGuard")
        archiveClassifier.set("")
        dependsOn(":api:jar", ":wg-compat:jar")
        from(project(":api").sourceSets["main"].output)
        from(project(":wg-compat").sourceSets["main"].output)
        from(universe.output)
        // LGPL-3.0 obliges us to ship the license texts alongside the compat layer's classes.
        from(project(":wg-compat").file("COPYING")) { into("META-INF/licenses/wg-compat") }
        from(project(":wg-compat").file("COPYING.LESSER")) { into("META-INF/licenses/wg-compat") }
        from(project(":wg-compat").file("README.md")) {
            into("META-INF/licenses/wg-compat")
            rename { "README-wg-compat.md" }
        }
        configurations = project.configurations.runtimeClasspath.map { setOf(it) }
        dependencies {
            exclude { it.moduleGroup != "org.bstats" && it.moduleGroup != "xyz.xenondevs.invui" }
        }
        relocate("org.bstats", "com.tricrotism.uworldguard.metrics")
        relocate("xyz.xenondevs.invui", "com.tricrotism.uworldguard.lib.invui")
    }

    assemble {
        dependsOn(shadowJar)
    }

    runServer {
        minecraftVersion(libs.versions.minecraft.get())
        jvmArgs("-Xms2G", "-Xmx2G")
    }

    runPaper.folia.registerTask {
        minecraftVersion(libs.versions.minecraft.get())
        jvmArgs("-Xms2G", "-Xmx2G")
    }

    processResources {
        val props = mapOf(
            "version" to version.toString(),
            "description" to (rootProject.description ?: "")
        )

        inputs.properties(props)
        filesMatching("paper-plugin.yml") {
            expand(props)
        }
    }
}
