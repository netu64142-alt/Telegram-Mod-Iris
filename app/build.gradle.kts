plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val telegramApiIdValue = providers.gradleProperty("telegramApiId").orElse("").get()
val telegramApiHashValue = providers.gradleProperty("telegramApiHash").orElse("").get()

android {
    namespace = "app.iris.telegram"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.iris.telegram"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        buildConfigField("String", "TELEGRAM_API_ID", "\"${providers.gradleProperty(\"telegramApiId\").orNull ?: \"\"}\"")
        buildConfigField("String", "TELEGRAM_API_HASH", "\"${providers.gradleProperty(\"telegramApiHash\").orNull ?: \"\"}\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.annotation:annotation:1.9.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
