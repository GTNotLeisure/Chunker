plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

val runConfigs = listOf(
    "runClient" to "run/client",
    "runClient17" to "run/client_new",
    "runClient21" to "run/client_new",
    "runClient25" to "run/client_new",
    "runServer" to "run/server",
    "runServer17" to "run/server_new",
    "runServer21" to "run/server_new",
    "runServer25" to "run/server_new"
)

runConfigs.forEach { (taskName, path) ->
    tasks.named<JavaExec>(taskName) {
        workingDir = file(path)
        doFirst { workingDir.mkdirs() }
    }
}

tasks.jar {
    from("LICENSE")
    exclude("dev/chunker/trim/**")
}

val trimJar = tasks.register<Jar>("trimJar") {
    archiveClassifier.set("trim")
    from(sourceSets.main.get().output.classesDirs) {
        include(
            "dev/chunker/trim/**",
            "dev/chunker/area/**",
            "dev/chunker/storage/WorldLock*.class",
            "dev/chunker/storage/Regions*.class",
            "dev/chunker/storage/ChunkMetadata*.class"
        )
    }
    from(sourceSets.main.get().resources) {
        include("assets/chunker/lang/*.lang")
    }
    from("LICENSE")
    manifest.attributes("Main-Class" to "dev.chunker.trim.OfflineTrim")
}
tasks.named<Zip>("apiJar") {
    exclude("**/*.java")
}

tasks.assemble { dependsOn(trimJar) }
