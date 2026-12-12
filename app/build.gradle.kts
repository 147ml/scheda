plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "com.scheda.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.scheda.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 84
        versionName = "3.11.18"

        ndk {
            // 发布包只带 arm64-v8a（x86_64 仅供模拟器调试）。
            // 需要在 x86_64 模拟器上调试时加：-PSCHEDA_X86=true
            abiFilters += if (providers.gradleProperty("SCHEDA_X86").orNull == "true")
                listOf("arm64-v8a", "x86_64") else listOf("arm64-v8a")
        }
    }

    chaquopy {
        defaultConfig {
            // 构建用 Python 解释器：优先项目内 .venv（uv venv --python 3.11 创建），与 shell PATH 上的
            // `python` 是哪个版本无关（Chaquopy 只认 3.11，版本不符会直接报 not a valid Python 3.11 command）。
            // 没有 .venv 时退回 PATH；显式覆盖用 -PSCHEDA_BUILD_PYTHON=<路径> 或同名环境变量。
            val venvPython = rootProject.file(".venv/Scripts/python.exe").takeIf { it.exists() }
                ?: rootProject.file(".venv/bin/python").takeIf { it.exists() }
            buildPython(
                providers.gradleProperty("SCHEDA_BUILD_PYTHON").orNull
                    ?: venvPython?.absolutePath
                    ?: "python"
            )
            version = "3.11"
            pip {
                install("ezdxf")
                install("numpy")
            }
        }
    }

    // 签名密钥不入库：有 release.keystore 就用正式签名，没有则退回 debug 签名，
    // 保证任何人 clone 下来都能直接编译（正式密钥只在本地或 CI 私密环境提供）。
    // 凭据读取顺序：-P 参数 / 环境变量 / ~/.gradle/gradle.properties。
    fun secret(key: String, fallback: String): String =
        providers.gradleProperty(key).orNull
            ?: System.getenv(key)
            ?: fallback

    val releaseKeystore = rootProject.file("release.keystore")
    signingConfigs {
        if (releaseKeystore.exists()) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = secret("SCHEDA_STORE_PASSWORD", "")
                keyAlias = secret("SCHEDA_KEY_ALIAS", "147ml")
                keyPassword = secret("SCHEDA_KEY_PASSWORD", "")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (releaseKeystore.exists()) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = false
    }

    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md")
        }
    }
}

base {
    archivesName = "Schedav${android.defaultConfig.versionName}"
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")

    implementation("com.google.code.gson:gson:2.11.0")

    // 增量更新：BSDIFF40 补丁合成（纯 Java；commons-compress 为其传递依赖，
    // 客户端的 BZip2 解压即来自它）。单测里同时用它生成补丁做交叉对拍。
    implementation("io.sigpipe:jbsdiff:1.0")

    // 液态玻璃效果（Kyant0 Backdrop，Apache 2.0）——NudgePad 微调键用
    implementation("io.github.kyant0:backdrop:1.0.6")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.0")

    implementation("androidx.documentfile:documentfile:1.0.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}
