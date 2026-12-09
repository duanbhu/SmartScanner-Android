plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}
group = "com.smartscanner"
version = "2.0.0"
android {
    namespace = "com.smartscanner.barcode"
    compileSdk = 35
    defaultConfig { minSdk = 26; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    publishing { singleVariant("release") { withSourcesJar() } }
}
dependencies {
    api(project(":scanner-engine-api"))
    implementation("io.github.zxing-cpp:android:3.1.1") {
        // The Java adapter uses the wrapper's stable JVM API with the SDK's existing runtimes.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
        exclude(group = "androidx.camera", module = "camera-core")
    }
    implementation("androidx.camera:camera-core:1.4.2")
    testImplementation("junit:junit:4.13.2")
}
afterEvaluate {
    publishing {
        publications { create<MavenPublication>("release") { from(components["release"]); artifactId = project.name } }
        repositories { maven { name = "distribution"; url = uri(rootProject.layout.buildDirectory.dir("repository")) } }
    }
}
