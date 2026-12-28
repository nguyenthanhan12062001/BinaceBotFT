pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "BotFT"

include(":app")
include(":core:model")
include(":core:common")
include(":core:engine")
include(":core:data")
include(":core:designsystem")

include(":feature:onboarding:api")
include(":feature:onboarding:impl")
include(":feature:dashboard:api")
include(":feature:dashboard:impl")
include(":feature:chart:api")
include(":feature:chart:impl")
include(":feature:positions:api")
include(":feature:positions:impl")
include(":feature:history:api")
include(":feature:history:impl")
include(":feature:backtest:api")
include(":feature:backtest:impl")
include(":feature:logs:api")
include(":feature:logs:impl")
include(":feature:settings:api")
include(":feature:settings:impl")
