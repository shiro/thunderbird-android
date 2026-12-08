plugins {
    id(ThunderbirdPlugins.Library.android)
}

android {
    namespace = "net.thunderbird.feature.push"
}

dependencies {
    api(projects.feature.account.api)

    implementation(libs.androidx.activity)
    implementation(libs.kotlinx.coroutines.core)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
