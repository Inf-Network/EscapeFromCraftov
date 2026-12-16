plugins { java }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/") {
        content { includeGroup("me.clip") }
    }
}

dependencies {
    implementation(project(":core"))
    compileOnly(libs.paper.api)
    compileOnly("me.clip:placeholderapi:2.12.3") { isTransitive = false }
}

tasks.jar {
    archiveFileName.set("craftov-paper-bridge.jar")
    val runtime = configurations.runtimeClasspath.get()
    dependsOn(runtime)
    from({ runtime.map { zipTree(it) } }) {
        include("net/infnetwork/snowball/craftov/core/network/PublicCounts.class")
        include("net/infnetwork/snowball/craftov/core/network/PublicQueues.class")
    }
}
