
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.google.devtools.ksp)
    alias(libs.plugins.secrets)
    alias(libs.plugins.google.services)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

android {
    namespace = "com.example"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.anvil.samai"
        minSdk = 24
        targetSdk = 36
        versionCode = 54
        versionName = "1.0.55"

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"

        val envGeminiKey = (
            providers.environmentVariable("GEMINI_API_KEY").orNull
                ?: providers.environmentVariable("GOOGLE_API_KEY").orNull
                ?: providers.gradleProperty("GEMINI_API_KEY").orNull
                ?: ""
            )
            .trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "ENV_GEMINI_API_KEY", "\"$envGeminiKey\"")

        val envBackupGeminiKeysList = buildList {
            val combinedRaw = providers.environmentVariable("GEMINI_BACKUP_API_KEYS").orNull
                ?: providers.gradleProperty("GEMINI_BACKUP_API_KEYS").orNull
                ?: ""
            if (combinedRaw.isNotBlank()) add(combinedRaw)
            for (idx in 2..10) {
                val keyVar = providers.environmentVariable("GEMINI_API_KEY_$idx").orNull
                    ?: providers.gradleProperty("GEMINI_API_KEY_$idx").orNull
                    ?: ""
                if (keyVar.isNotBlank()) add(keyVar)
            }
        }
        val envGeminiBackupKeys = envBackupGeminiKeysList.joinToString(",")
            .trim()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "ENV_GEMINI_BACKUP_API_KEYS", "\"$envGeminiBackupKeys\"")

        val envSimliKey = (
            providers.environmentVariable("SIMLI_API_KEY").orNull
                ?: providers.gradleProperty("SIMLI_API_KEY").orNull
                ?: ""
            )
            .trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "ENV_SIMLI_API_KEY", "\"$envSimliKey\"")

        val envBackupSimliKeysList = buildList {
            val combinedRaw = providers.environmentVariable("SIMLI_BACKUP_API_KEYS").orNull
                ?: providers.gradleProperty("SIMLI_BACKUP_API_KEYS").orNull
                ?: ""
            if (combinedRaw.isNotBlank()) add(combinedRaw)
            for (idx in 2..10) {
                val keyVar = providers.environmentVariable("SIMLI_API_KEY_$idx").orNull
                    ?: providers.gradleProperty("SIMLI_API_KEY_$idx").orNull
                    ?: ""
                if (keyVar.isNotBlank()) add(keyVar)
            }
        }
        val envSimliBackupKeys = envBackupSimliKeysList.joinToString(",")
            .trim()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "ENV_SIMLI_BACKUP_API_KEYS", "\"$envSimliBackupKeys\"")

        val envAnnouncementUrl = (
            providers.environmentVariable("ANNOUNCEMENT_URL").orNull
                ?: providers.gradleProperty("ANNOUNCEMENT_URL").orNull
                ?: ""
            )
            .trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "ENV_ANNOUNCEMENT_URL", "\"$envAnnouncementUrl\"")
    }

    // ==========================================
    // RELEASE KEY : SIGNATURE OBLIGATOIRE
    // ==========================================

    signingConfigs {
        create("release") {

            // GitHub Actions transmet KEYSTORE_PATH.
            // En local, le fichier attendu est app/release.jks.
            val keystorePath = System.getenv("KEYSTORE_PATH")
                ?: "${rootDir}/app/release.jks"

            val keystoreFile = file(keystorePath)

            val storePass =
                System.getenv("STORE_PASSWORD") ?: ""

            val alias =
                System.getenv("KEY_ALIAS") ?: ""

            val keyPass =
                System.getenv("KEY_PASSWORD") ?: ""

            storeFile = keystoreFile
            storePassword = storePass
            keyAlias = alias
            keyPassword = keyPass
        }
    }

    // ==========================================
    // BUILD TYPES
    // ==========================================

    buildTypes {

        release {

            isCrunchPngs = false

            // Configuration similaire à Biblio BF
            isMinifyEnabled = false
            isShrinkResources = false

            proguardFiles(
                getDefaultProguardFile(
                    "proguard-android-optimize.txt"
                ),
                "proguard-rules.pro"
            )

            val releaseConfig =
                signingConfigs.getByName("release")

            val hasReleaseStoreFile = releaseConfig.storeFile?.isFile == true
            val hasStorePassword = !releaseConfig.storePassword.isNullOrBlank()
            val hasKeyAlias = !releaseConfig.keyAlias.isNullOrBlank()
            val hasKeyPassword = !releaseConfig.keyPassword.isNullOrBlank()

            gradle.taskGraph.whenReady {
                val buildingRelease = allTasks.any { task ->
                    task.project.path == project.path &&
                        (task.name.contains("Release", ignoreCase = true))
                }
                if (buildingRelease) {
                    // Vérification du fichier Release Key
                    if (!hasReleaseStoreFile) {
                        throw GradleException(
                            "ERREUR RELEASE : fichier release.jks introuvable. " +
                            "Vérifie KEYSTORE_PATH."
                        )
                    }

                    // Vérification du mot de passe du keystore
                    if (!hasStorePassword) {
                        throw GradleException(
                            "ERREUR RELEASE : KEYSTORE_PASSWORD manquant."
                        )
                    }

                    // Vérification de l'alias
                    if (!hasKeyAlias) {
                        throw GradleException(
                            "ERREUR RELEASE : KEY_ALIAS manquant."
                        )
                    }

                    // Vérification du mot de passe de la clé privée
                    if (!hasKeyPassword) {
                        throw GradleException(
                            "ERREUR RELEASE : KEY_PASSWORD manquant."
                        )
                    }
                }
            }

            // SIGNATURE RELEASE OBLIGATOIRE
            // Aucun recours à la clé Debug.
            signingConfig = releaseConfig
        }

        debug {
            signingConfig =
                signingConfigs.getByName("debug")
        }
    }

    // ==========================================
    // JAVA
    // ==========================================

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // ==========================================
    // COMPOSE ET BUILD CONFIG
    // ==========================================

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // ==========================================
    // LINT
    // ==========================================

    lint {
        checkReleaseBuilds = false
        disable += "InvalidFragmentVersionForActivityResult"
    }

    // ==========================================
    // TESTS
    // ==========================================

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // ==========================================
    // DEPENDENCIES INFO
    // ==========================================

    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }
}

// ==============================================
// SECRETS GRADLE
// ==============================================

secrets {
    propertiesFileName = ".env"
    defaultPropertiesFileName = ".env.example"

    ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

// ==============================================
// GOOGLE SERVICES
// ==============================================

googleServices {
    missingGoogleServicesStrategy =
        MissingGoogleServicesStrategy.WARN
}

// ==============================================
// DEPENDENCIES
// ==============================================

dependencies {

    // Platform BOMs
    implementation(platform(libs.androidx.compose.bom))
    implementation(platform(libs.firebase.bom))

    // Firebase (Auth, Firestore, Messaging, Storage, Functions)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    // implementation(libs.firebase.messaging) // Supprimé : remplacé par RemoteAnnouncementManager via GitHub Pages
    // implementation(libs.firebase.ai) // Remplacé par l'API directe Google Gemini (GEMINI_API_KEY)
    // implementation(libs.firebase.appcheck)
    // implementation(libs.firebase.appcheck.recaptcha)
    // implementation(libs.firebase.appcheck.debug)
    implementation("com.google.firebase:firebase-storage")
    implementation("com.google.firebase:firebase-functions")

    // Core & Security
    implementation(libs.androidx.core.ktx)
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // Compose UI & Material
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)

    // Architecture & Lifecycle
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    // Room Persistence
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Serialization & Coroutines
    implementation(libs.kotlinx.serialization.json)

    // Networking & Media
    implementation(libs.retrofit)
    implementation(libs.converter.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.logging.interceptor)
    implementation(libs.coil.compose)
    implementation(libs.youtube.player)
    // implementation(libs.generativeai) // Remplacé par Firebase AI Logic (libs.firebase.ai)

    // Credentials & Identity
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)

    // CameraX (Live Video Call Preview, Torch & Frame Analysis)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // WebRTC (Streaming temps réel avatar vidéo Simli)
    implementation(libs.stream.webrtc.android)

    // Unit Testing
    testImplementation(libs.junit)
    testImplementation(libs.androidx.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)

    // Instrumentation Testing (Disabled per policy)
    // androidTestImplementation(libs.androidx.junit)
    // androidTestImplementation(libs.androidx.espresso.core)
    // androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    // Debug tooling
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
