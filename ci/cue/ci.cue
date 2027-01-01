package ci

import (
	"github.com/pyrlyn/ci/pipeline"
	shared "github.com/pyrlyn/ci/steps"
)

// CI installs the oldest mise that mise.toml allows, so min_version is the only place that names the version.
_#MiseVersion: {
	name:                "Read the mise version (mise.toml)"
	id:                  "mise"
	"working-directory": "packages"
	run: """
		version=$(sed -n 's/^min_version = "\\([0-9][0-9.]*\\)".*/\\1/p' mise.toml)
		[ -n "$version" ] || { echo "no min_version in mise.toml" >&2; exit 1; }
		echo "version=$version" >> "$GITHUB_OUTPUT"

		"""
}

// The gate of every package: `./gradlew check` (compile, the host's tests, ktlint, detekt) as each
// package's AGENTS.md defines it, one job per Gradle build. macOS arm64 is the host every package
// targets and the one gradle/verification-metadata.xml was written on. The checkout goes to
// `packages/`, where each build looks for its sibling builds (shared-settings, pyrlyn-kit, ...).
//
// Order: ktlint and detekt on Linux, then the macOS jobs. A failed job stops the rest. A pull
// request starts CI once, when it is opened or marked ready for review; drafts and later pushes
// start nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit
// (ci-command.yml). GitHub does not count such a run on the pull request, so `manual-result` copies
// its result to the commit.
workflows: ci: {
	name: "CI"
	on: {
		push: branches: ["main"]
		pull_request: {
			branches: ["main"]
			types:    pipeline.#PullRequestTypes
		}
		workflow_dispatch: null
	}

	// A pull request and the manual runs on its branch share a group, so a new run replaces the old one.
	concurrency: pipeline.#Concurrency & {#push: "ref", "cancel-in-progress": "${{ github.event_name != 'push' }}"}
	permissions: contents: "read"
	jobs: {
		workflows: pipeline.#Generated
		// Reads the sources only, so it needs neither Kotlin/Native nor Conan. `./gradlew check` below runs
		// both linters again. shared-settings applies neither of them.
		lint: {
			name:              "ktlint and detekt"
			if:                pipeline.#NotDraft
			"runs-on":         "ubuntu-latest"
			"timeout-minutes": 45
			steps: [{
				uses: shared.#Actions.checkout.ref
				with: {
					path:                  "packages"
					"persist-credentials": false
				}
			}, _#MiseVersion, {
				name: "Install the JDK (mise.toml)"
				uses: shared.#Actions.mise.ref
				with: {
					version:           "${{ steps.mise.outputs.version }}"
					install_args:      "java"
					working_directory: "packages"
				}
			}, {
				uses: shared.#Actions.setupGradle.ref
			}, {
				name:                "Lint every package"
				"working-directory": "packages"
				run: """
					for package in pyrlyn-*/; do
					  echo "::group::$package"
					  (cd "$package" && ./gradlew ktlintCheck detekt --console=plain)
					  echo "::endgroup::"
					done

					"""
			}]
		}
		check: {
			name:              "check (${{ matrix.package }})"
			needs:             ["workflows", "lint"]
			"runs-on":         "macos-26"
			"timeout-minutes": 60
			strategy: {
				"fail-fast": true
				matrix: package: [
					"shared-settings",
					"pyrlyn-adwaita",
					"pyrlyn-fluent",
					"pyrlyn-glass",
					"pyrlyn-kit",
					"pyrlyn-macos",
					"pyrlyn-snapshot",
					"pyrlyn-sync",
					"pyrlyn-taskboard",
					"pyrlyn-wasm",
					"pyrlyn-webgl",
				]
			}
			steps: [{
				uses: shared.#Actions.checkout.ref
				with: {
					path:                  "packages"
					"persist-credentials": false
				}
			}, _#MiseVersion, {
				name: "Install the JDK and Conan (mise.toml)"
				uses: shared.#Actions.mise.ref
				with: {
					version:           "${{ steps.mise.outputs.version }}"
					working_directory: "packages"
				}
			}, {

				// pyrlyn-glass's Android target. AGP only downloads missing SDK packages when their licences are already
				// accepted, and cmdline-tools 23 no longer accepts them with `sdkmanager --licenses`; installing a package by
				// name does. The platform follows pyrlyn.android.compileSdk (AGP names API N's platform android-N.0), the build
				// tools are the AGP 9.5 default.
				name:                "Install the Android SDK packages"
				"working-directory": "packages"
				run: """
					compile_sdk=$(sed -n 's/^pyrlyn.android.compileSdk=//p' pyrlyn-glass/gradle.properties)
					sdkmanager "platforms;android-$compile_sdk.0" "build-tools;36.0.0" > /dev/null

					"""
			}, {
				uses: shared.#Actions.setupGradle.ref
			}, {
				name: "Cache the Kotlin/Native toolchain"
				uses: shared.#Actions.cache.ref
				with: {
					path:           "~/.konan"
					key:            "konan-${{ runner.os }}-${{ runner.arch }}-${{ hashFiles('packages/**/build.gradle.kts') }}"
					"restore-keys": "konan-${{ runner.os }}-${{ runner.arch }}-"
				}
			}, {

				// pyrlyn-kit's conan script reads Kotlin/Native's konan.properties while Gradle creates the
				// mingwX64 task, before the Kotlin Gradle plugin downloads Kotlin/Native, so a cold
				// ~/.konan failed there. The archive comes from Maven Central, where the plugin fetches
				// it too, checked against pyrlyn-kit/gradle/verification-metadata.xml.
				name:                "Fetch Kotlin/Native on a cold cache"
				"working-directory": "packages"
				run: """
					version=$(sed -n 's/.*kotlin("multiplatform") version "\\(.*\\)".*/\\1/p' pyrlyn-kit/build.gradle.kts)
					name="kotlin-native-prebuilt-$version-macos-aarch64.tar.gz"
					dist="$HOME/.konan/kotlin-native-prebuilt-macos-aarch64-$version"
					[ -f "$dist/konan/konan.properties" ] && exit 0
					expected=$(grep -A1 "<artifact name=\\"$name\\">" pyrlyn-kit/gradle/verification-metadata.xml | sed -n 's/.*sha256 value="\\([0-9a-f]*\\)".*/\\1/p')
					[ -n "$expected" ] || { echo "no checksum for $name" >&2; exit 1; }
					url="https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/$version/$name"
					curl --proto '=https' --tlsv1.2 -fsSL --retry 3 -o "$RUNNER_TEMP/$name" "$url"
					echo "$expected  $RUNNER_TEMP/$name" | shasum -a 256 -c -
					mkdir -p "$HOME/.konan"
					tar -xzf "$RUNNER_TEMP/$name" -C "$HOME/.konan"
					[ -f "$dist/konan/konan.properties" ] || { echo "konan.properties is not in $dist" >&2; exit 1; }

					"""
			}, {

				// shared-settings has no wrapper of its own; pyrlyn-kit's (the same Gradle version) builds it.
				name:                "Check"
				"working-directory": "packages/${{ matrix.package }}"
				run: """
					if [ -x ./gradlew ]; then gradle=./gradlew; else gradle="../pyrlyn-kit/gradlew -p ."; fi
					$gradle check --console=plain

					"""
			}]
		}
		"manual-result": pipeline.#ManualResult & {needs: ["workflows", "lint", "check"]}
	}
}
