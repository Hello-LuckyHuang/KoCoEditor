plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    jvm()
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        jvmMain.dependencies {
            implementation(libs.jediterm)
            implementation(libs.pty4j)
            implementation(libs.miuix.window)
            implementation(libs.jna.platform)
            implementation(libs.flatlaf)
            implementation(libs.kotlinx.coroutinesCore)
            implementation(libs.lsp4j)
        }
    }
}

tasks.named<Test>("jvmTest") {
    inputs.property("pythonIntegration", providers.environmentVariable("MTE_TEST_PYLSP").orElse("0"))
}
