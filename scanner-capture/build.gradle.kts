plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}
group = "com.smartscanner"
version = "2.0.0"
android {
    namespace = "com.smartscanner.capture"
    compileSdk = 35
    defaultConfig { minSdk = 26; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    testOptions.unitTests.isReturnDefaultValues = true
    publishing { singleVariant("release") { withSourcesJar() } }
}
dependencies {
    api("androidx.camera:camera-camera2:1.4.2")
    api("androidx.camera:camera-lifecycle:1.4.2")
    api("androidx.camera:camera-view:1.4.2")
    implementation(libs.androidx.core.ktx)
    api(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.mockk:mockk:1.14.11")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

afterEvaluate {
    publishing {
        publications { create<MavenPublication>("release") { from(components["release"]); artifactId = project.name } }
        repositories { maven { name = "distribution"; url = uri(rootProject.layout.buildDirectory.dir("repository")) } }
    }
}
