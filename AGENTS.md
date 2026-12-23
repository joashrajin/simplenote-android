# Instructions

This file provides guidance to coding agents when working with code in this repository.

## General Approach

- Analyze assumptions and provide counterpoints — prioritize truth over agreement.
- Treat me as an expert Android developer. Give overviews, not tutorials.
- Always give an overview of the solution before diving into implementation (unless explicitly asked to implement right away).
- Do not add comments for trivial logic or when the name is descriptive enough.
- **Skills are mandatory workflows** — when a skill is triggered (via `/command` or trigger phrases), follow its SKILL.md phases strictly. NEVER skip approval gates. Present plan and STOP before writing code.

## Architecture Overview

**Simplenote for Android** is a note-taking app using Simperium for real-time sync. Built with Kotlin/Java, Dagger Hilt for DI, and Android Architecture Components (ViewModel, LiveData, Coroutines).

**Stack**: Kotlin + Java, Android SDK (min 23 / target 36 / compile 36), AGP 9.5, Kotlin 2.4, Dagger Hilt 2.60 (KSP), Simperium sync, Sentry crash reporting

### Module Structure

```
:Simplenote       — Main application (com.automattic.simplenote)
:baselineprofile  — Baseline profile generator and startup benchmarks (com.automattic.simplenote.baselineprofile)
```

### Code Navigation (package: `com.automattic.simplenote`)

| To find...                        | Look in...                                                       |
|-----------------------------------|------------------------------------------------------------------|
| Activities & Fragments            | `Simplenote/src/main/java/.../simplenote/` (root package)        |
| Authentication / login flow       | `authentication/` (SignInFragment, MagicLink*, NewCredentials*)   |
| Dependency injection (Hilt)       | `di/` (AppModule, etc.)                                          |
| Data models                       | `models/` (Note, Tag, etc.)                                      |
| API / networking                  | `networking/` (SimpleHttp, etc.)                                 |
| Repository layer                  | `repositories/` (Simperium-backed repos)                         |
| Business logic                    | `usecases/`                                                      |
| ViewModels                        | `viewmodels/`                                                    |
| Utility functions                 | `utils/`                                                         |
| Analytics / tracking              | `analytics/`                                                     |
| Custom views / widgets            | `widgets/`                                                       |
| Unit tests                        | `Simplenote/src/test/java/.../simplenote/`                       |
| Instrumented tests                | `Simplenote/src/androidTest/java/.../simplenote/`                |
| Release config / versioning       | `version.properties` (root)                                      |
| Fastlane / release automation     | `fastlane/`                                                      |
| CI pipelines                      | `.github/workflows/android-ci.yml`, `.buildkite/pipeline.yml`, `.buildkite/release-build.yml`, `.buildkite/release-pipelines/` |

### Key Architectural Patterns

1. **MVVM with Use Cases** — ViewModels consume use cases and repositories. LiveData for UI observation.
2. **Repository pattern** — Simperium buckets wrapped in repository classes for data access.
3. **Dagger Hilt DI** — Constructor injection throughout; modules in `di/`.
4. **Simperium sync** — Real-time sync via Simperium SDK. Notes and Tags stored as Simperium `Bucket` objects.
5. **Magic link authentication** — Passwordless auth flow alongside traditional email/password.

### Common Pitfalls

Based on recent merged PRs:
- **Android version-specific crashes** — Widget and activity lifecycle issues on newer Android versions (e.g., Android 16). Test across API levels.
- **Release branch merge conflicts** — `release/X.Y` branches must be merged back to `trunk` carefully. Changelog files often conflict.
- **Fastlane variable scoping** — Ruby variable references in Fastlane lanes can silently be nil if mistyped.

## Git Operations (CRITICAL)
- **NEVER commit without explicit permission**
- **NEVER push without explicit permission**
- **NEVER create a PR without explicit permission**
- When asked to "fix" or "update" something, that does NOT imply permission to commit/push
- Always wait for explicit "commit", "push", or "create PR" commands

## Bootstrap

```bash
bundle install
git config core.hooksPath .githooks
a8c-secrets decrypt
```

Enabling `.githooks` activates `.githooks/pre-commit`, which checks the lines a commit adds against `.editorconfig` and runs RuboCop on staged Ruby files (see Formatting & Lint Checks).

Secrets decrypt to `~/.a8c-secrets/<repo-id>/`, where `<repo-id>` is the content of `.a8c-secrets/repo-id`.
Without them, debug builds fall back to `Simplenote/secrets.properties-example` and logging in fails; release builds refuse to run.

## Build Commands

```bash
# Build all modules
./gradlew assembleDebug

# Build individual modules
./gradlew :Simplenote:assembleDebug
./gradlew :baselineprofile:assemble

# Install on device
./gradlew :Simplenote:installDebug

# Lint (all modules)
./gradlew lintDebug
./gradlew lintRelease

# Lint (individual modules)
./gradlew :Simplenote:lintDebug
./gradlew :Simplenote:lintRelease

# Kotlin formatting check (files changed since origin/trunk, or -PspotlessRatchetFrom=<ref>)
./gradlew spotlessCheck

# Auto-format the same files
./gradlew spotlessApply

# Unit tests and Roborazzi screenshot verification in one pass (matches CI)
./gradlew --stacktrace :Simplenote:verifyRoborazziDebug

# Unit tests (all modules)
./gradlew --stacktrace testDebugUnitTest

# Unit tests (Simplenote only — where most tests live)
./gradlew :Simplenote:testDebugUnitTest

# Specific test class
./gradlew :Simplenote:testDebugUnitTest --tests "com.automattic.simplenote.viewmodels.TagsViewModelTest" --info

# Specific test method
./gradlew :Simplenote:testDebugUnitTest --tests "com.automattic.simplenote.viewmodels.TagsViewModelTest.testMethodName" --info

# Verify release R8 minification (no release signing secrets required)
./gradlew --stacktrace :Simplenote:minifyReleaseWithR8

# Ruby lint (matches Dangerfile)
bundle exec rubocop --force-exclusion

# Verify all GitHub Actions workflows pin external references to 40-character commit SHAs
./tools/check-workflow-pinning.sh
```

### Formatting & Lint Checks

- **Git pre-commit hook** (`.githooks/pre-commit`, enabled via `git config core.hooksPath .githooks`): checks the lines a commit adds (LF line endings, no trailing whitespace, 120 characters for `.kt`/`.kts`) and final newlines, so older problems in a file don't block a change. It runs `bundle exec rubocop --force-exclusion` on staged Ruby files (`*.rb`, `Fastfile`, `Gemfile`, `Dangerfile`), and only warns if RuboCop can't run.
- **Ruby lint**: `bundle exec rubocop --force-exclusion` (uses `.rubocop.yml`, matching `Dangerfile`).
- **Android CI parity**: `.github/workflows/android-ci.yml` runs `:Simplenote:verifyRoborazziDebug` (unit tests and screenshots), `:Simplenote:minifyReleaseWithR8`, `lintDebug`, `assembleDebug`, and `:Simplenote:connectedDebugAndroidTest` on an emulator.

### Robolectric Unit Test Synchronization

- **Avoid unconditional wall-clock sleeps**: Do not add fixed `SETTLE_MILLIS` or multi-hundred-millisecond `Thread.sleep` loops to wait for background work in unit tests. They slow down `:Simplenote:verifyRoborazziDebug` in CI and mask race conditions.
- **Use `RobolectricTestSync`** (`Simplenote/src/test/java/com/automattic/simplenote/RobolectricTestSync.kt`):
  - `RobolectricTestSync.waitUntil(what) { predicate }` — drains the main looper and polls an explicit state predicate with a short bounded interval until it holds.
  - `RobolectricTestSync.waitWithoutMainLooper(what) { predicate }` — polls off-main-thread progress without draining the main looper.
  - `RobolectricTestSync.settleApp(application, *activities, advanceLooper = ...)` — drains the main looper, advances virtual looper time when flushing delayed handlers/autosaves, and waits for Simperium bucket executors, `NoteWriteQueue`, and UI coroutine jobs to become idle.
  - `RobolectricTestSync.settleSyncedApp(app, server)` — waits until `SyncedApp` buckets, change threads, client executor, and `FakeSimperiumServer` are idle.
  - `RobolectricTestSync.waitUntilBucketExecutorIdle(bucket)` — waits for a bucket's backing `ThreadPoolExecutor` to drain.
- **Local verification**: Run `./gradlew --stacktrace :Simplenote:verifyRoborazziDebug` (or scoped `./gradlew :Simplenote:testDebugUnitTest --tests "<ClassName>"` while iterating) to verify unit tests and Roborazzi screenshot goldens locally.

### Build Configuration

- Versions defined in root `build.gradle` (Kotlin, AGP, Hilt, Sentry versions) and `version.properties` (app version)
- JDK runtime pinned in `.java-version` for local and CI builds (currently JDK 21)
- Java 11 bytecode target (`compileOptions` 11; AGP 9 built-in Kotlin derives `jvmTarget` from it)
- ViewBinding enabled
- Pushes to `trunk` and `release/*` (as well as pull requests) trigger `.github/workflows/android-ci.yml`
- Buildkite release builds (`.buildkite/release-build.yml`) run `./gradlew --stacktrace --no-build-cache :Simplenote:verifyRoborazziDebug` in parallel with the release APK build and gate Google Play and GitHub Release uploads on both passing
- Max line length: 120 characters (`.editorconfig`)
- `spotlessCheck` runs only the ktlint rules enabled in `.editorconfig`, on whole Kotlin files changed since `origin/trunk`; pass `-PspotlessRatchetFrom=<ref>` when `origin` is not the repository you branched from. No detekt
- Gradle build cache is enabled globally in `gradle.properties` (`org.gradle.caching=true`); pass `--no-build-cache` to bypass cached outputs for a single invocation
- A project file that a unit test opens by path must be declared as a test input (`testOptions` in `Simplenote/build.gradle`); otherwise a change to that file reuses the last cached pass
- Non-release variants (`debug`, `screenshots`) use stable `"dev"` values for `BuildConfig.BUILD` and `BuildConfig.BUILD_HASH` to preserve build-cache hits across commits; pass `-PincludeGitHash=true` to embed the live git commit hash locally (`release` builds always embed live git values)
- Fastlane release and prototype builds pass `--no-build-cache`; prototype builds also pass `-PincludeGitHash=true`

## GitHub Commands

```bash
PAGER=cat gh pr list
PAGER=cat gh pr view <NUMBER>
PAGER=cat gh pr view <NUMBER> --comments
PAGER=cat gh pr diff <NUMBER>
```

## PR Conventions

- Default branch: **`trunk`**
- Branch naming: `username/kebab-case-description`
- Title format: `[Category] Description` for categorized work (e.g., `[Tooling]`, `[Analysis]`); plain description for app changes
- Labels: `[Type] Bug`, `[Type] UX`, `[Type] Debt`, `tooling`, `Core`, `crash`, `[priority] high`
- Issue tracking: Linear (`SIMPL-`, `AINFRA-`) and GitHub Issues
- PRs target `trunk` (except hotfixes targeting `release/X.Y`)
- Small, focused PRs preferred (1-7 files, under 50 lines)

## PR Template

```markdown
### Fix
<description of what was fixed/added, with links/screenshots if applicable>

### Test
1. Step-by-step testing instructions

### Review
<instructions for reviewers>

### Release
<release notes statement, or note that release notes are not needed>
```

## Skills

| Skill       | Trigger phrases                                                                                  |
|-------------|--------------------------------------------------------------------------------------------------|
| `implement` | "implement", "fix this", "work on this", "build this", "add feature", any implementation request |

### Skill execution rules (CRITICAL)
- When a skill is triggered (via `/command` or matching trigger phrases), you MUST follow the skill's phases **sequentially and completely**
- **NEVER skip a phase that requires user approval** — if a phase says "STOP and wait for approval", you must STOP
- The skill's SKILL.md is your instruction set — treat each phase gate as a hard blocker, not a suggestion
- Do NOT write production code before the plan phase is explicitly approved by the user
