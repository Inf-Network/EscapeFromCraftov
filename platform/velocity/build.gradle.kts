plugins { java }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(25) }

dependencies {
    implementation(project(":core"))
    compileOnly("com.velocitypowered:velocity-api:4.1.0-SNAPSHOT")
    compileOnly("net.luckperms:api:5.5")
}

tasks.jar {
    archiveFileName.set("craftov-velocity.jar")
    val cp = configurations.runtimeClasspath.get()
    dependsOn(cp)
    from({ cp.map { zipTree(it) } }) { include("net/infnetwork/snowball/craftov/core/network/**") }
}
