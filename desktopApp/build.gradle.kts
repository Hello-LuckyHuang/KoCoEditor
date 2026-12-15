import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutinesSwing)
    implementation(libs.lsp4j)

    testImplementation(libs.kotlin.test)
}

tasks.test {
    inputs.property("pythonIntegration", providers.environmentVariable("MTE_TEST_PYLSP").orElse("0"))
}

compose.desktop {
    application {
        mainClass = "com.helloluckyhuang.mytextediter.MainKt"
        jvmArgs += listOf(
            "-Xms32m", "-Xmx768m", "-XX:TieredStopAtLevel=1", "-Dfile.encoding=UTF-8",
            "-XX:+UseSerialGC", "-Dswing.useSystemFontSettings=false", "-Dsun.java2d.d3d=false",
            "-Dskiko.renderApi=SOFTWARE"
        )

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "MyTextEditer"
            modules("jdk.charsets", "jdk.unsupported", "java.logging", "java.management", "jdk.unsupported.desktop")
            packageVersion = "1.0.0"
        }
    }
}
