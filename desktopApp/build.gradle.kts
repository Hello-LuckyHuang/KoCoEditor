import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    implementation(project(":shared"))
    // The Compose compiler plugin also checks the launcher's compile classpath.
    implementation(libs.compose.runtime)
}

compose.desktop {
    application {
        mainClass = "com.helloluckyhuang.mytextediter.MainKt"
        jvmArgs += listOf(
            "-Xms32m", "-Xmx768m", "-XX:TieredStopAtLevel=1", "-Dfile.encoding=UTF-8",
            "-XX:+UseSerialGC", "-Dskiko.renderApi=SOFTWARE",
            // The Windows host otherwise initializes a separate D3D device
            // before ComposeWindow can show the software-rendered Skia frame.
            "-Dsun.java2d.d3d=false"
        )

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "MyTextEditer"
            modules("jdk.charsets", "jdk.unsupported", "java.logging", "java.management", "jdk.unsupported.desktop")
            packageVersion = "1.0.0"
        }
    }
}
