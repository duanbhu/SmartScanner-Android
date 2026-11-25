plugins { id("org.jetbrains.kotlin.jvm"); `maven-publish` }
group = "com.smartscanner"
version = "2.0.1"
kotlin { jvmToolchain(17) }
java { withSourcesJar() }
dependencies { testImplementation("junit:junit:4.13.2"); testImplementation("org.json:json:20240303") }
tasks.test { systemProperty("scanner.fixtures", rootProject.file("../tests/Fixtures").absolutePath) }
publishing {
    publications { create<MavenPublication>("release") { from(components["java"]); artifactId = project.name } }
    repositories { maven { name = "distribution"; url = uri(rootProject.layout.buildDirectory.dir("repository")) } }
}
