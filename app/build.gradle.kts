plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sing.spike"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sing.spike"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-t0"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    // 刻意零依赖: 不引 AndroidX/Compose/Material —— 单 Activity + 经典 View + 自绘 Canvas，
    // 把构建链与运行时的变量降到最少（T0 spike 定夺，理由见 README）
}
