plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}
group = "com.smartscanner"
version = "2.0.0"
android {
    namespace = "com.smartscanner.google"
    compileSdk = 35
    defaultConfig { minSdk = 26; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    publishing { singleVariant("release") { withSourcesJar() } }
}
dependencies {
    api(project(":scanner-engine-api"))
    // Bundled models: first use works offline and does not wait for Play Services downloads.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
}
afterEvaluate {
    publishing {
        publications { create<MavenPublication>("release") { from(components["release"]); artifactId = project.name } }
        repositories { maven { name = "distribution"; url = uri(rootProject.layout.buildDirectory.dir("repository")) } }
    }
}
