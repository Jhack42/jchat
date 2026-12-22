
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "com.example.jchat"

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.jchat"
        minSdk = 29
        targetSdk = 36

        versionCode = providers.gradleProperty("jchatVersionCode")
            .map(String::toInt)
            .getOrElse(1)

        versionName = providers.gradleProperty("jchatVersionName")
            .getOrElse("1.0.0")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val appLinkHost = providers.gradleProperty("jchatAppLinkHost")
            .getOrElse("youtube.jakdev.com")

        require(
            Regex("^(?=.{1,253}$)([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)(\\.([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?))*$")
                .matches(appLinkHost)
        ) {
            "jchatAppLinkHost debe ser un nombre de dominio sin esquema, ruta ni puerto."
        }

        manifestPlaceholders["jchatAppLinkHost"] = appLinkHost

        val backendUrl = providers.gradleProperty("jchatBackendUrl")
            .getOrElse("http://10.0.2.2:8080")

        buildConfigField("String", "JCHAT_BACKEND_URL", "\"$backendUrl\"")

        val githubOwner = providers.gradleProperty("jchatGithubOwner")
            .getOrElse("Jhack42")

        val githubRepository = providers.gradleProperty("jchatGithubRepository")
            .getOrElse("jchat")

        require(Regex("^[A-Za-z0-9_.-]+$").matches(githubOwner)) {
            "jchatGithubOwner debe ser un nombre de usuario u organización de GitHub."
        }

        require(Regex("^[A-Za-z0-9_.-]+$").matches(githubRepository)) {
            "jchatGithubRepository debe ser un nombre de repositorio de GitHub."
        }

        buildConfigField("String", "JCHAT_GITHUB_OWNER", "\"$githubOwner\"")
        buildConfigField("String", "JCHAT_GITHUB_REPOSITORY", "\"$githubRepository\"")

        buildConfigField(
            "boolean",
            "FCM_ENABLED",
            file("google-services.json").exists().toString()
        )
    }

    signingConfigs {
        create("release") {
            val keystorePath = providers.gradleProperty("JCHAT_RELEASE_STORE_FILE")
                .orElse(providers.environmentVariable("JCHAT_RELEASE_STORE_FILE"))
                .orNull

            val storePass = providers.gradleProperty("JCHAT_RELEASE_STORE_PASSWORD")
                .orElse(providers.environmentVariable("JCHAT_RELEASE_STORE_PASSWORD"))
                .orNull

            val keyPass = providers.gradleProperty("JCHAT_RELEASE_KEY_PASSWORD")
                .orElse(providers.environmentVariable("JCHAT_RELEASE_KEY_PASSWORD"))
                .orNull

            val alias = providers.gradleProperty("JCHAT_RELEASE_KEY_ALIAS")
                .orElse(providers.environmentVariable("JCHAT_RELEASE_KEY_ALIAS"))
                .orNull

            if (
                keystorePath != null &&
                storePass != null &&
                keyPass != null &&
                alias != null
            ) {
                storeFile = file(keystorePath)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")

            isMinifyEnabled = false

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.telecom)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    implementation(libs.bouncycastle)
    implementation(libs.kotlin.bip39)
    implementation(libs.okhttp)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.androidx.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.webrtc.android)
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
