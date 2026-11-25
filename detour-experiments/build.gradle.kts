plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.vanniktech.maven.publish)
}

// Released together with detour-sdk, at its version: the release bumps only detour-sdk/build.gradle.kts.
evaluationDependsOn(":detour-sdk")
version = project(":detour-sdk").version
val sdkVersion = project.version.toString()

android {
    namespace = "com.swmansion.detour.experiments"
    compileSdk = 34

    defaultConfig {
        minSdk = 21
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "SDK_HEADER_VALUE", "\"detour-experiments-android/$sdkVersion\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // android.util.Log in the code under test returns instead of throwing.
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(project(":detour-sdk"))
    // The public API has suspend functions and a StateFlow.
    api(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.gson)
    implementation(libs.androidx.lifecycle.process)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
}

mavenPublishing {
    coordinates("com.swmansion.detour", "detour-experiments", sdkVersion)
    publishToMavenCentral()
    signAllPublications()
    pom {
        name = "Detour Experiments for Android"
        description = "A/B/n experiments and feature flags for apps that use the Detour Android SDK."
        url = "https://github.com/software-mansion-labs/android-detour"
        licenses {
            license {
                name = "The MIT License"
                url = "http://www.opensource.org/licenses/mit-license.php"
            }
        }
        scm {
            connection = "scm:git:git://github.com/software-mansion-labs/android-detour.git"
            developerConnection = "scm:git:ssh://github.com/software-mansion-labs/android-detour.git"
            url = "https://github.com/software-mansion-labs/android-detour"
        }
        developers {
            developer {
                id = "swmansion"
                name = "Software Mansion"
                email = "contact@godetour.dev"
            }
        }
    }
}
