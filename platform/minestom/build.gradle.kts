plugins { application }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))

dependencies {
    implementation(project(":storage"))
    implementation("net.minestom:minestom:2026.05.17-1.21.11")
    // Use the same primitive queue API as the pinned Minestom runtime.
    implementation("it.unimi.dsi:fastutil:8.5.18")
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("org.yaml:snakeyaml:2.5")
    implementation("org.slf4j:slf4j-api:2.0.18")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.18")
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    applicationName = "craftov"
    mainClass.set("net.infnetwork.snowball.craftov.minestom.Server")
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true")
}

tasks.test { useJUnitPlatform() }
tasks.named<JavaExec>("run") { standardInput = System.`in` }

tasks.processResources {
    from(rootProject.file("src/main/resources")) {
        include("items.yml", "loot.yml", "skins.yml", "config.yml", "ui/screens.json",
            "ui/terminal.json", "ui/operator.json", "ui/raid.json", "ui/deploy.json",
            "ui/compact_*.json", "ui/tasks.json", "ui/season.json", "ui/collection.json", "ui/reward-panels.json", "ui/fontwidth.json")
        into("content")
    }
}
