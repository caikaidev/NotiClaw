# Repository Guidelines

## Project Structure & Module Organization
The single `app` module holds source, tests, and ProGuard rules; shared Gradle logic lives in `build.gradle.kts`, `settings.gradle.kts`, and `gradle/` version catalogs. Production Compose code sits under `app/src/main/java/dev/ian/noticlaw`, resources in `app/src/main/res`, and manifest definitions in `app/src/main/AndroidManifest.xml`. JVM unit tests belong in `app/src/test`, while instrumentation and Compose UI tests live in `app/src/androidTest`. Keep experimental assets or plugins inside module-level subpackages so notification, LLM routing, and plugin layers stay isolated.

## Build, Test, and Development Commands
Use `./gradlew assembleDebug` to compile the debug APK and validate dependency wiring. `./gradlew :app:installDebug` pushes the build to a connected emulator or device for manual verification. Run `./gradlew lintDebug` before review to surface Android + Compose lint issues. Execute `./gradlew testDebugUnitTest` for JUnit-based logic coverage and `./gradlew connectedDebugAndroidTest` to run Espresso/Compose instrumentation suites.

## Coding Style & Naming Conventions
Write Kotlin with 4-space indentation, trailing commas disabled, and idiomatic null-safety. Prefer top-level Compose functions with descriptive PascalCase names (e.g., `NotificationStreamScreen`) and hoist state to view models or controllers where possible. Keep packages under `dev.ian.noticlaw` grouped by feature (e.g., `notifications`, `plugins`). Resource IDs follow `snake_case` with type prefixes (`string/noti_summary`). Run Android Studio’s “Reformat Code” and Compose preview inspections before pushing.

## Testing Guidelines
Unit tests rely on JUnit 4; mirror the class under test and suffix with `Test` (e.g., `NotificationRouterTest`). Compose UI and service integrations must include instrumentation specs in `app/src/androidTest` using `AndroidJUnitRunner`, Espresso, and `compose.ui.test`. When adding automation, verify both `testDebugUnitTest` and `connectedDebugAndroidTest` pass locally; target meaningful coverage on notification filtering, JSON plugin parsing, and LLM routing fallbacks.

## Commit & Pull Request Guidelines
Follow a conventional commit style such as `feat: add gateway plugin loader` or `fix: guard null payload`. Each commit should remain focused on one logical change and include any migration or config updates. Pull requests need: a concise summary, testing evidence (`testDebugUnitTest`, screenshots, or screen recordings for UI touches), linked issues or TODO references, and notes on privacy considerations (e.g., BYOK handling). Avoid committing API keys; store secrets in `local.properties` or developer machines only.
