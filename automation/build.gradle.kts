plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.friday.assistant.automation"
    compileSdk = 37

    defaultConfig {
        minSdk = 35
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":settings"))
    implementation(libs.kotlinx.coroutines.core)
}
