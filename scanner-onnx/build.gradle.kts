plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}
group = "com.smartscanner"
version = "3.0.0"
android {
    namespace = "com.paddle.ocr"
    compileSdk = 35
    defaultConfig { minSdk = 26; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    publishing { singleVariant("release") { withSourcesJar() } }
}
dependencies {
    testImplementation(libs.junit)
    implementation(project(":scanner-engine-api"))
    implementation(libs.onnxruntime.android)
    implementation(libs.opencv.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
}
afterEvaluate {
    publishing {
        publications { create<MavenPublication>("release") { from(components["release"]); artifactId = project.name } }
        repositories { maven { name = "distribution"; url = uri(rootProject.layout.buildDirectory.dir("repository")) } }
    }
}
