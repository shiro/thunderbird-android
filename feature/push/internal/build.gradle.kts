plugins {
    id(ThunderbirdPlugins.Library.androidCompose)
}

android {
    namespace = "net.thunderbird.feature.push.internal"
    resourcePrefix = "push_"
}

dependencies {
    api(projects.feature.push.api)

    implementation(projects.backend.api)
    implementation(projects.core.android.account)
    implementation(projects.core.preference.api)
    implementation(projects.core.ui.compose.common)
    implementation(projects.core.ui.theme.api)
    implementation(projects.feature.mail.folder.api)
    implementation(projects.legacy.core)

    implementation(libs.androidx.work.runtime)
    implementation(libs.unifiedpush.connector)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
