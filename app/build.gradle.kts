import java.net.URI
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// 로컬 설정 주입
//
// local.properties 는 .gitignore 로 제외되어 저장소에 올라가지 않는다.
// 주소·토큰·API 키는 모두 여기서 읽어 BuildConfig 상수로 넣는다.
// 값이 비어 있으면 앱은 "설정 안 됨" 상태로 동작하고, 실행 중에
// 설정 화면에서 입력한 값이 우선한다.
//
// 항목별 설명과 예시는 local.properties.example 참고.
// ---------------------------------------------------------------------------
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun localValue(name: String, fallback: String = ""): String {
    val raw = (localProperties.getProperty(name) ?: "").trim()
    return raw.ifBlank { fallback }
}

fun buildConfigString(name: String, fallback: String = ""): String {
    val value = localValue(name, fallback)
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

    return "\"$value\""
}

// 단일 설정과 목록을 합쳐 호스트별로 한 번만 HTTP 예외를 등록한다.
val configuredLanHosts = (
    localValue("DESK_LAN_URLS").split(',') + localValue("DESK_LAN_URL")
).mapNotNull { value ->
    runCatching { URI(value.trim()).host }.getOrNull()
}.plus(localValue("DESK_LAN_HOST"))
    .map { it.lowercase() }
    .filter { it.isNotBlank() && it !in setOf("ws.bus.go.kr", "swopenapi.seoul.go.kr") }
    .distinct()

/**
 * network_security_config.xml 을 빌드 시 생성한다.
 *
 * 공개 저장소에는 개인 LAN IP 가 들어가지 않고, 각자 local.properties 에
 * 적은 주소만 평문 HTTP 예외로 들어간다. 서울시 API 2곳은 HTTPS 를
 * 제공하지 않아 항상 예외로 둔다.
 */
abstract class GenerateNetworkSecurityConfig : DefaultTask() {

    @get:Input
    abstract val lanHosts: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val xmlDir = outputDir.get().asFile.resolve("xml")
        xmlDir.mkdirs()

        val lines = mutableListOf(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>",
            "<!--",
            "    빌드 시 app/build.gradle.kts 가 생성한다. 직접 수정하지 말 것.",
            "    평문 HTTP 는 서울시 버스·지하철 API 와 (설정한 경우) 집 PC LAN 주소에만 허용한다.",
            "-->",
            "<network-security-config>",
            "    <base-config cleartextTrafficPermitted=\"false\" />",
            "",
            "    <domain-config cleartextTrafficPermitted=\"true\">",
            "        <domain includeSubdomains=\"true\">ws.bus.go.kr</domain>",
            "        <domain includeSubdomains=\"true\">swopenapi.seoul.go.kr</domain>"
        )

        for (host in lanHosts.get()) {
            lines += "        <domain includeSubdomains=\"false\">$host</domain>"
        }

        lines += listOf(
            "    </domain-config>",
            "</network-security-config>",
            ""
        )

        xmlDir.resolve("network_security_config.xml")
            .writeText(lines.joinToString("\n"))
    }
}

androidComponents {
    onVariants { variant ->
        val capitalised = variant.name.replaceFirstChar { it.uppercase() }

        val generate = tasks.register<GenerateNetworkSecurityConfig>(
            "generate${capitalised}NetworkSecurityConfig"
        ) {
            lanHosts.set(configuredLanHosts)
        }

        variant.sources.res?.addGeneratedSourceDirectory(
            generate,
            GenerateNetworkSecurityConfig::outputDir
        )
    }
}

android {
    namespace = "com.suin.pickledesk"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.suin.pickledesk"

        minSdk = 24
        targetSdk = 34

        versionCode = 11
        versionName = "1.3.5"

        // --- 홈서버 / 터널 / 알림 ---------------------------------------
        // 비어 있으면 앱은 설정 화면에서 입력한 주소만 사용한다.
        buildConfigField(
            "String",
            "DEFAULT_SERVER_URL",
            buildConfigString("DESK_SERVER_URL")
        )

        buildConfigField(
            "String",
            "DEFAULT_API_TOKEN",
            buildConfigString("DESK_API_TOKEN")
        )

        buildConfigField(
            "String",
            "DEFAULT_LAN_SERVER_URL",
            buildConfigString("DESK_LAN_URL")
        )

        buildConfigField(
            "String",
            "DEFAULT_LAN_SERVER_URLS",
            buildConfigString("DESK_LAN_URLS")
        )

        buildConfigField(
            "String",
            "DEFAULT_HOME_SSID",
            buildConfigString("DESK_HOME_SSID")
        )

        buildConfigField(
            "String",
            "DEFAULT_NTFY_TOPIC",
            buildConfigString("DESK_NTFY_TOPIC")
        )

        // CCTV 감지 알림 전용 ntfy 토픽.
        // 서버 터널 주소 조회용 토픽과 별도로 사용한다.
        buildConfigField(
            "String",
            "CCTV_NTFY_TOPIC",
            buildConfigString("CCTV_NTFY_TOPIC")
        )

        buildConfigField(
            "String",
            "DEFAULT_NTFY_HOST",
            buildConfigString("DESK_NTFY_HOST")
        )

        // --- 대중교통 API 키 --------------------------------------------
        buildConfigField(
            "String",
            "DEFAULT_PUBLIC_DATA_API_KEY",
            buildConfigString("PUBLIC_DATA_API_KEY")
        )

        buildConfigField(
            "String",
            "DEFAULT_SEOUL_SUBWAY_API_KEY",
            buildConfigString("SEOUL_SUBWAY_API_KEY")
        )

        // --- Spotify ---------------------------------------------------
        buildConfigField(
            "String",
            "DEFAULT_SPOTIFY_CLIENT_ID",
            buildConfigString("SPOTIFY_CLIENT_ID")
        )

        // --- 날씨 좌표 (기본값: 서울시청) --------------------------------
        buildConfigField(
            "String",
            "DEFAULT_WEATHER_LAT",
            buildConfigString("DESK_WEATHER_LAT", "37.5665")
        )

        buildConfigField(
            "String",
            "DEFAULT_WEATHER_LON",
            buildConfigString("DESK_WEATHER_LON", "126.9780")
        )

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        // 배포용 debug 빌드.
        //
        // 서명은 기본 debug keystore 그대로 쓴다. 서명이 바뀌면 adb install -r
        // 덮어쓰기가 거부되어 기기에 저장된 설정(서버 주소·알람)이 날아간다.
        // 대신 android:debuggable 만 꺼서 "디버그 가능 앱" 호환성 경고를 없앤다.
        debug {
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
        }

        release {
            isMinifyEnabled = false

            proguardFiles(
                getDefaultProguardFile(
                    "proguard-android-optimize.txt"
                ),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        // .so 를 APK 안에서 압축하지 않고 16KB 경계에 맞춰 둔다.
        // Android 15+ 16KB 페이지 크기 기기에서 그대로 매핑된다.
        jniLibs {
            useLegacyPackaging = false
        }

        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform(
        "androidx.compose:compose-bom:2024.06.00"
    )

    implementation(composeBom)

    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.2")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation(
        "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1"
    )

    // CameraX
    // 1.3.x 의 libimage_processing_util_jni.so 는 ELF LOAD 세그먼트가
    // 4KB(0x1000) 정렬이라 16KB 페이지 크기 기기에서 호환성 경고가 뜬다.
    // 1.4.x 부터 16KB(0x4000) 정렬로 배포된다.
    val cameraXVersion = "1.4.2"

    implementation("androidx.camera:camera-core:$cameraXVersion")
    implementation("androidx.camera:camera-camera2:$cameraXVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraXVersion")
}
