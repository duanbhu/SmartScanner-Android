plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}
group = "com.smartscanner"
version = "3.0.0"
android {
    namespace = "com.smartscanner.camera"
    compileSdk = 35
    defaultConfig { minSdk = 26; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    publishing { singleVariant("release") { withSourcesJar() } }
}
dependencies {
    testImplementation(libs.junit)
    api(project(":scanner-capture"))
    if (providers.gradleProperty("smartscannerGoogle").orNull == "true") {
        androidTestImplementation(project(":scanner-google"))
    }
    androidTestImplementation(project(":scanner-barcode"))
    androidTestImplementation("com.google.zxing:core:3.5.3")
    if (providers.gradleProperty("smartscannerMLKitBarcode").orNull == "true") androidTestImplementation(project(":scanner-barcode-mlkit"))
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    implementation(libs.androidx.core.ktx)
    api(project(":scanner-core"))
    androidTestImplementation(project(":scanner-onnx"))
    api(project(":scanner-engine-api"))
    implementation(libs.kotlinx.coroutines.android)
    api("androidx.camera:camera-camera2:1.4.2")
    api("androidx.camera:camera-lifecycle:1.4.2")
    api("androidx.camera:camera-view:1.4.2")
    api(libs.androidx.lifecycle.runtime.ktx)
    api("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
}
afterEvaluate {
    publishing {
        publications { create<MavenPublication>("release") { from(components["release"]); artifactId = project.name } }
        repositories { maven { name = "distribution"; url = uri(rootProject.layout.buildDirectory.dir("repository")) } }
    }
}
