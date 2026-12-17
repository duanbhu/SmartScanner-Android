plugins { alias(libs.plugins.android.application); alias(libs.plugins.kotlin.android) }
android {
 namespace = "com.smartscanner.sample.java"
 compileSdk = 35
 defaultConfig { applicationId = "com.smartscanner.sample.java"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "3.0.0" }
 buildTypes { debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }; release { ndk { abiFilters += "arm64-v8a" }; isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) } }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
}
dependencies {
 implementation(project(":scanner-sdk"))
 if (providers.gradleProperty("smartscannerCodeOnly").orNull != "true") implementation(project(":scanner-onnx"))
 implementation(project(if (providers.gradleProperty("smartscannerMLKitBarcode").orNull == "true") ":scanner-barcode-mlkit" else ":scanner-barcode"))
 if (providers.gradleProperty("smartscannerGoogle").orNull == "true") implementation(project(":scanner-google"))
}
