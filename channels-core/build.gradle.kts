plugins {
    id("project-conventions")
    id("maven-publish-conventions")
}

kotlin {
    sourceSets {
        val commonMain by getting {
            dependencies {
                api(libs.kotlin.coroutines)
                implementation(libs.stately.collections)
            }
        }

        val commonTest by getting {
            dependencies {
                implementation(libs.kotlin.coroutines.test)
            }
        }

        val jvmAndroidMain by getting {
            dependencies {
                implementation(libs.jctools)
            }
        }
    }
}

// AllocationTest counts the bytes a path allocates. Whether the JIT's escape analysis removes a short-lived object
// depends on how far the caller inlines, so the tests turn it off and see every allocation the code makes.
tasks.named<Test>("jvmTest") {
    jvmArgs("-XX:-DoEscapeAnalysis")
}
