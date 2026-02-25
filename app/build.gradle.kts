plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.dxrkfuture.usbhuskplayer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dxrkfuture.usbhuskplayer"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // НАСТРОЙКИ ДЛЯ НАТИВНОГО КОДА
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++14"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }

        ndk {
            // Указываем только arm64
            abiFilters += "arm64-v8a"
            debugSymbolLevel = "SYMBOL_TABLE"
        }
    }

    buildTypes {
        debug {
            packaging {
                // Исключаем дублирование библиотек .so файлов
                jniLibs.excludes += listOf(
                    "**/libavcodec.so",
                    "**/libavformat.so",
                    "**/libswresample.so",
                    "**/libavfilter.so",
                    "**/libavutil.so"
                )
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // КОНФИГУРАЦИЯ СБОРКИ НАТИВНОГО КОДА
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // УБЕДИТЕСЬ, ЧТО JNI LIBRARIES ВКЛЮЧЕНЫ
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    // Указываем версию NDK
    ndkVersion = "27.0.12077973"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
    }

    packaging {
        // Выбираем первые конфликтующие библиотеки .so файлов
        jniLibs.pickFirsts += listOf(
            "lib/arm64-v8a/libavcodec.so",
            "lib/arm64-v8a/libavformat.so",
            "lib/arm64-v8a/libswresample.so",
            "lib/arm64-v8a/libavfilter.so",
            "lib/arm64-v8a/libavutil.so"
        )

        // Если есть другие ресурсы для исключения, добавьте их так:
        // resources.excludes += listOf("META-INF/*.md")
    }

    lint {
        disable.add("NullSafeMutableLiveData")
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.monitor)
    implementation(libs.androidx.junit.ktx)
    implementation(libs.firebase.crashlytics.buildtools)
    implementation(libs.androidx.navigation.runtime.android)
    implementation(libs.androidx.appcompat)
    testImplementation(libs.junit.junit)
    androidTestImplementation(libs.junit.junit)
    androidTestImplementation(libs.junit.junit)

    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.documentfile)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("androidx.media:media:1.7.0")
}