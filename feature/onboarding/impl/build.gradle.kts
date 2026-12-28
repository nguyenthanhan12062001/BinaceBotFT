plugins { alias(libs.plugins.android.library); alias(libs.plugins.kotlin.compose) }
android {
  namespace = "com.nexo.binance.feature.onboarding.impl"
  compileSdk = 37
  defaultConfig { minSdk = 24 }
  compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
  buildFeatures { compose = true }
}
dependencies {
  api(project(":feature:onboarding:api"))
  implementation(project(":core:designsystem"))
  implementation(project(":core:data"))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
}
