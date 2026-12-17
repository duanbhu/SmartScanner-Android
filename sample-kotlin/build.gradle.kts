plugins { alias(libs.plugins.android.application); alias(libs.plugins.kotlin.android) }
android {
 namespace = "com.smartscanner.sample.kotlin"
 compileSdk = 35
 defaultConfig { applicationId = "com.smartscanner.sample.kotlin"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "3.0.0" }
 buildTypes { debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }; release { ndk { abiFilters += "arm64-v8a" }; isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) } }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
}
dependencies {
 implementation(project(":scanner-sdk"))
 if (providers.gradleProperty("smartscannerCodeOnly").orNull != "true") implementation(project(":scanner-onnx"))
 implementation(project(":scanner-barcode-mlkit"))
 if (providers.gradleProperty("smartscannerGoogle").orNull == "true") implementation(project(":scanner-google"))
}
