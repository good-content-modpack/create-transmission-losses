import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import groovy.json.JsonSlurper
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.JarFile

plugins {
    id("net.minecraftforge.gradle") version "6.0.54"
    id("org.spongepowered.mixin") version "0.7.38"
    jacoco
    kotlin("jvm") version "1.9.22"
}

val minecraftVersion = project.property("minecraft_version") as String
val forgeVersion = project.property("forge_version") as String
val kffVersion = project.property("kff_version") as String
val createVersion = project.property("create_version") as String
val createVersionRange = project.property("create_version_range") as String
val ponderVersion = project.property("ponder_version") as String
val modId = project.property("mod_id") as String
val modName = project.property("mod_name") as String
val modVersion = project.property("mod_version") as String
val buildJvmVersion = 17

group = "com.goodcontent"
version = modVersion

base {
    archivesName.set(property("artifact_name") as String)
}

repositories {
    mavenCentral()
    maven("https://maven.minecraftforge.net")
    maven("https://repo.spongepowered.org/repository/maven-public/")
    maven("https://maven.createmod.net")
    maven("https://thedarkcolour.github.io/KotlinForForge/")
    maven("https://maven.tterrag.com/")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(buildJvmVersion))
    withSourcesJar()
}

kotlin {
    jvmToolchain(buildJvmVersion)
}

minecraft {
    mappings("official", minecraftVersion)

    runs {
        configureEach {
            workingDirectory(project.file("run"))
            property("forge.logging.markers", "REGISTRIES")
            property("forge.logging.console.level", "debug")
            mods {
                create(modId) {
                    source(sourceSets.main.get())
                }
            }
        }

        create("client") {
            property("forge.enabledGameTestNamespaces", modId)
        }

        create("server") {
            property("forge.enabledGameTestNamespaces", modId)
            arg("--nogui")
        }

        create("gameTestServer") {
            property("forge.enabledGameTestNamespaces", modId)
        }

        create("data") {
            args(
                "--mod", modId,
                "--all",
                "--output", file("src/generated/resources").absolutePath,
                "--existing", file("src/main/resources").absolutePath
            )
        }
    }
}

sourceSets.main {
    resources.srcDir("src/generated/resources")
}

dependencies {
    minecraft("net.minecraftforge:forge:$minecraftVersion-$forgeVersion")
    implementation(fg.deobf("com.simibubi.create:create-$minecraftVersion:$createVersion:slim"))
    implementation(fg.deobf("dev.engine-room.flywheel:flywheel-forge-1.20.1:1.0.5"))
    implementation(fg.deobf("net.createmod.ponder:Ponder-Forge-$minecraftVersion:$ponderVersion"))
    implementation(fg.deobf("io.github.llamalad7:mixinextras-forge:0.3.6"))
    implementation(fg.deobf("com.tterrag.registrate:Registrate:MC1.20-1.3.3"))
    implementation("thedarkcolour:kotlinforforge:$kffVersion")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
}

tasks.processResources {
    val props = mapOf(
        "modId" to modId,
        "modName" to modName,
        "modVersion" to modVersion,
        "minecraftVersion" to minecraftVersion,
        "forgeVersion" to forgeVersion,
        "createVersion" to createVersion,
        "createVersionRange" to createVersionRange,
        "kffVersion" to kffVersion
    )
    inputs.properties(props)
    filesMatching("META-INF/mods.toml") {
        expand(props)
    }
}

// Fresh native RunConfig preparation and strict diagnostics/count checks.
apply(from = "gradle/native-gametest-fixture.gradle")

tasks.named<Jar>("jar") {
    destinationDirectory.set(layout.buildDirectory.dir("dev-libs"))
    archiveClassifier.set("dev")
    finalizedBy("reobfJar")
}

fun verifyMixinArtifact(runtimeJar: File) {
    val configName = "transmission_losses.mixins.json"
    JarFile(runtimeJar).use { jar ->
        val manifest = jar.manifest?.mainAttributes?.getValue("MixinConfigs")?.split(',')?.map(String::trim).orEmpty()
        check(configName in manifest) { "Runtime manifest does not register $configName" }
        val config = jar.getJarEntry(configName) ?: error("Runtime JAR is missing $configName")
        val data = jar.getInputStream(config).reader().use(JsonSlurper()::parse) as? Map<*, *> ?: error("Invalid $configName")
        check("refmap" !in data) { "Runtime mixin config still declares a refmap" }
        check(jar.entries().asSequence().none { it.name.endsWith(".refmap.json") }) { "Runtime JAR unexpectedly packages a refmap" }
        val expectedPackage = "com.goodcontent.transmissionlosses.mixin"
        val common = listOf("StressCalculatorMixin", "NetworkDirtyMixin", "KineticSpeedMixin")
        val client = listOf("OverlayMixin")
        check(data["package"] == expectedPackage && data["mixins"] == common && data["client"] == client) {
            "Unexpected transmission runtime mixin population"
        }
        for (entry in common + client) check(jar.getJarEntry(expectedPackage.replace('.', '/') + "/$entry.class") != null) {
            "Missing runtime mixin class: $entry"
        }
    }
}

val stageRuntimeJar by tasks.registering {
    group = "build"
    description = "Stages the successful in-place ForgeGradle reobfuscation to the canonical runtime path."
    val reobf = tasks.named<net.minecraftforge.gradle.userdev.tasks.RenameJarInPlace>("reobfJar")
    val remapped = reobf.flatMap { it.input }
    val canonical = layout.buildDirectory.file("libs/${base.archivesName.get()}-$version.jar")
    dependsOn(reobf)
    inputs.file(remapped).withPropertyName("reobfuscatedJar")
    outputs.file(canonical)
    outputs.upToDateWhen { false }
    doLast {
        check(reobf.get().state.didWork && reobf.get().state.failure == null) { "Expected a successful in-place reobfJar producer" }
        val source = remapped.get().asFile.toPath()
        verifyMixinArtifact(source.toFile())
        val target = canonical.get().asFile.toPath()
        Files.createDirectories(target.parent)
        val scratch = Files.createTempFile(target.parent, ".transmission-stage-", ".jar")
        try {
            Files.copy(source, scratch, StandardCopyOption.REPLACE_EXISTING)
            check(Files.mismatch(source, scratch) == -1L) { "Staged runtime differs from reobfJar output" }
            Files.move(scratch, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(scratch) }
    }
}

val verifyRuntimeMixinMetadata by tasks.registering {
    group = "verification"
    description = "Verifies that the runtime JAR does not declare or package a missing Mixin refmap."
    dependsOn(stageRuntimeJar)
    doLast {
        val runtimeJar = layout.buildDirectory.file("libs/${base.archivesName.get()}-$version.jar").get().asFile
        verifyMixinArtifact(runtimeJar)
    }
}

stageRuntimeJar.configure {
    finalizedBy(verifyRuntimeMixinMetadata)
}

tasks.named("assemble") {
    dependsOn(stageRuntimeJar)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    finalizedBy("jacocoTestReport")
}

tasks.register("headlessGameTest") {
    group = "verification"
    description = "Runs Forge game tests in a headless dedicated server."
    dependsOn(tasks.named("runGameTestServer"))
}

jacoco {
    toolVersion = "0.8.12"
}

val requiredCoverageClasses = listOf(
    "com.goodcontent.transmissionlosses.network.NetworkScanner",
    "com.goodcontent.transmissionlosses.network.LossCache",
    "com.goodcontent.transmissionlosses.network.CachedLoss",
    "com.goodcontent.transmissionlosses.network.NetworkId",
    "com.goodcontent.transmissionlosses.network.TransmissionBreakdown"
)
val verifyCoverageInputs by tasks.registering {
    dependsOn(tasks.test)
    doLast {
        val completed = tasks.test.get()
        val state = completed.state
        check(state.failure == null && (state.didWork || state.skipMessage in setOf("UP-TO-DATE", "FROM-CACHE"))) {
            "Coverage requires an executed or input-identical cached test"
        }
        val data = completed.extensions.getByType<org.gradle.testing.jacoco.plugins.JacocoTaskExtension>().destinationFile
        check(data != null && data.isFile && data.length() > 0L) { "Missing execution data from test" }
        val compiled = sourceSets.main.get().output.classesDirs.files
        for (name in requiredCoverageClasses) {
            val path = name.replace('.', '/') + ".class"
            check(compiled.count { it.resolve(path).isFile } == 1) { "Missing or ambiguous coverage target: $name" }
        }
    }
}

tasks.jacocoTestReport {
    dependsOn(tasks.test, verifyCoverageInputs)
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test, verifyCoverageInputs)
    violationRules {
        rule {
            element = "CLASS"
            includes = requiredCoverageClasses
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.90".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                value = "COVEREDRATIO"
                minimum = "0.90".toBigDecimal()
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

tasks.register("verifyFast") {
    group = "verification"
    description = "Runs the fast deterministic verification lane."
    dependsOn(tasks.named("check"))
}

tasks.register("verifyFull") {
    group = "verification"
    description = "Runs the full verification lane, including headless Forge GameTests."
    dependsOn(tasks.named("verifyFast"))
    dependsOn(tasks.named("headlessGameTest"))
    dependsOn(verifyRuntimeMixinMetadata)
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

tasks.withType<KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
}

mixin {
    config("transmission_losses.mixins.json")
}
