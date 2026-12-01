# Toolchain

| Program | How to install | Why here | Source |
| --- | --- | --- | --- |
| JDK 21 | mise | Build and jvm target | https://openjdk.org |
| Gradle | wrapper | Build | https://github.com/gradle/gradle |
| Android SDK command-line tools 23.0 | mise (`android-sdk`) | Android target (AGP downloads the platform it compiles against) | https://developer.android.com/tools |
| Xcode | macOS | iOS targets (Kotlin/Native links against its SDK) | https://developer.apple.com/xcode/ |

## Gradle

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| Kotlin Multiplatform plugin | local | https://github.com/JetBrains/kotlin | jvm, wasmJs and iOS targets |
| Android Gradle Plugin 9.5.3 (`com.android.kotlin.multiplatform.library`) | local | https://developer.android.com/build | Android target |
| Compose Multiplatform | local | https://github.com/JetBrains/compose-multiplatform | The components' runtime, foundation, ui and material3 |
| shared-settings | local | packages/shared-settings | ktlint, detekt, repositories |
