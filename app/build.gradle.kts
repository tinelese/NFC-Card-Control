plugins { id("com.android.application") }
android {
    namespace = "io.github.tinelese.nfccardcontrol"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.tinelese.nfccardcontrol"
        minSdk = 33
        targetSdk = 36
        versionCode = 148
        versionName = "1.0.0"
        val releaseNotes = layout.projectDirectory.file("src/main/assets/release-notes/${versionName}.txt")
        check(!providers.fileContents(releaseNotes).asText.orNull.isNullOrBlank()) {
            "Missing bundled release notes for ${versionName}"
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
        }
    }
    packaging { resources { merges += "META-INF/xposed/*" } }
    lint { abortOnError = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
androidComponents {
    // AGP 9 defaults to debug-only unit tests; verify the actual shipped release variant too.
    beforeVariants(selector().withBuildType("release")) {
        it.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.enable = true
    }
}
dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("io.github.libxposed:api:102.0.0")
}
tasks.withType<Test>().configureEach {
systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    // Robolectric's Android 16 ApplicationSharedMemory shadow accesses FileDescriptor internals.
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
}
