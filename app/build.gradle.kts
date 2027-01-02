import java.util.Properties

plugins { id("com.android.application") }

val distributionProperties =
    Properties().apply {
        providers.environmentVariable("GALAXY_GLASS_SIGNING_PROPERTIES").orNull?.let { path ->
            file(path).reader(Charsets.UTF_8).use { load(it) }
            for (key in listOf("storeFile", "storePassword", "keyAlias", "keyPassword")) {
                check(!getProperty(key).isNullOrBlank()) {
                    "Missing release signing property: $key"
                }
            }
        }
    }

android {
    namespace = "net.ryuya_dev.galaxyglass"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "net.ryuya_dev.galaxyglass"
        minSdk = 35
        targetSdk = 37
        versionCode = 113
        versionName = "0.4.87"
        ndk {
            // Galaxy 実機は 64bit arm64-v8a 専用のため不要 ABI（libdexkit 等）を除外して APK を軽量化
            abiFilters += "arm64-v8a"
        }
    }
    androidResources {
        // 自アプリの翻訳ロケールのみを保持し、Material / AndroidX の未使用ロケールを除外
        localeFilters += listOf("en", "ja", "ko", "zh-rCN", "zh-rTW", "ru", "pt-rBR", "in", "tr", "es")
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    signingConfigs {
        if (!distributionProperties.isEmpty)
            create("distribution") {
                storeFile = file(distributionProperties.getProperty("storeFile"))
                storePassword = distributionProperties.getProperty("storePassword")
                keyAlias = distributionProperties.getProperty("keyAlias")
                keyPassword = distributionProperties.getProperty("keyPassword")
                enableV2Signing = true
                enableV3Signing = true
            }
    }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            vcsInfo { include = false }
            signingConfig = signingConfigs.findByName("distribution")
        }
    }
    packaging {
        jniLibs {
            // Vector / ホストプロセスからの直接ロードおよび 16KiB アライメント維持のため非圧縮配置を強制
            useLegacyPackaging = false
        }
        resources {
            // libxposed メタデータ (META-INF/xposed/**) と assets/** を残し、不要なメタデータのみ除外
            excludes +=
                listOf(
                    "DebugProbesKt.bin",
                    "kotlin/**",
                    "kotlin-tooling-metadata.json",
                    "META-INF/*.version",
                    "META-INF/androidx/**",
                    "META-INF/services/kotlinx.*",
                    "META-INF/LICENSE*",
                    "META-INF/NOTICE*",
                    "META-INF/DEPENDENCIES",
                    "META-INF/AL2.0",
                    "META-INF/LGPL2.1",
                    "META-INF/*.kotlin_module",
                    "META-INF/com/android/build/gradle/app-metadata.properties",
                )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = true }
}

dependencies {
    implementation("dev.ryuya.xposedkit:xposed-runtime-kit:0.2.2")
    implementation("org.luckypray:dexkit:2.3.1")
    implementation("io.github.libxposed:service:102.0.0")

    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("com.google.android.material:material:1.14.0")
    testImplementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito:mockito-core:5.25.0")
    testImplementation("io.github.libxposed:api:102.0.0")
}

val exportRuntimeComponents =
    tasks.register("exportRuntimeComponents") {
        doLast {
            val components =
                configurations
                    .getByName("debugRuntimeClasspath")
                    .resolvedConfiguration
                    .resolvedArtifacts
                    .map { it.moduleVersion.id.toString() }
                    .toSortedSet()
            val file = layout.buildDirectory.file("runtime-components.txt").get().asFile
            file.parentFile.mkdirs()
            file.writeText(components.joinToString("\n") + "\n")
        }
    }
val generatedLicenses = layout.buildDirectory.dir("generated/licenseAssets")

android.sourceSets
    .getByName("main")
    .assets
    .directories
    .add(generatedLicenses.get().asFile.absolutePath)

val dependencyLicenses =
    tasks.register("generateDependencyLicenses") {
        dependsOn(exportRuntimeComponents)
        inputs.file(rootProject.file("third_party/components.tsv"))
        inputs.dir(rootProject.file("third_party"))
        inputs.file(rootProject.file("LICENSE"))
        inputs.file(layout.buildDirectory.file("runtime-components.txt"))
        outputs.dir(generatedLicenses)
        doLast {
            val rows =
                rootProject
                    .file("third_party/components.tsv")
                    .readLines()
                    .filter { it.isNotBlank() && !it.startsWith("#") }
                    .map { it.split('\t') }
            val licensed = rows.map { it[0] }.toSet()
            val actual =
                layout.buildDirectory
                    .file("runtime-components.txt")
                    .get()
                    .asFile
                    .readLines()
                    .filter { it.isNotBlank() }
                    .toSet() + "io.github.libxposed:api:102.0.0"
            check(actual == licensed) {
                "Review dependency licenses: missing=${actual-licensed}; obsolete=${licensed-actual}"
            }
            val out = generatedLicenses.get().asFile
            out.mkdirs()
            rootProject.file("LICENSE").copyTo(out.resolve("APP_LICENSE.txt"), true)
            val texts = out.resolve("licenses")
            texts.mkdirs()
            val names = rows.map { it[2] }.toSet()
            // 以前の依存に由来する本文を差分ビルドの出力にも残さない。
            texts.listFiles().orEmpty().filter { it.isFile && it.name !in names }.forEach {
                check(it.delete()) { "Obsolete license asset: $it" }
            }
            for (name in names) {
                rootProject.file("third_party/$name").copyTo(texts.resolve(name), true)
            }
            out.resolve("THIRD_PARTY_NOTICES.txt").delete()
            out.resolve("LICENSE_CATALOG.tsv").writeText(
                rows.joinToString(separator = "\n", postfix = "\n") { it.joinToString("\t") },
            )
        }
    }

tasks.named("preBuild").configure { dependsOn(dependencyLicenses) }
