<div align="center">
<img src="docs/brand/MeguvizDrawable.svg" width="96" height="96" alt="MeguvizDrawable">

# MeguvizDrawable

**Reusable drawing recipes for Android Drawable and Jetpack Compose**

[Maven Central](https://central.sonatype.com/artifact/io.github.jichuo1.meguviz/meguviz-drawable-android) · [AI Integration & Migration Skill](.agents/skills/meguviz-drawable/SKILL.md) · [Quick start](#create-a-view-background) · [Fast paths](#fast-paths--anti-patterns) · [License](LICENSE)

</div>

Define a shape, fill, gradient or stroke as an immutable Java recipe. Use the same recipe for an Android `Drawable` or a Compose painter. Recipes are safe to share across threads and Views; each View gets its own drawable.

## Install

Enable `google()` and `mavenCentral()` in your Gradle repositories (no JitPack required). Android modules require `compileSdk` 37 or newer; `:core` and `:android` stay pure Java 8 with zero `kotlin-stdlib` dependency.

> **Release version (`1.2.3`) vs. published Maven Central baseline (`1.2.0`)**
> - **Current repository / `main` (`1.2.3`)**: built with Gradle `9.9.4`, AGP `9.5.3`, Kotlin `2.5.0` (metadata `2.5.0`, Kotlin consumers `2.4+`, recommended `2.5.0`), and Maven Central `io.github.jichuo1:lumen-engine:1.6.6`. Java bytecode floors are unchanged (Java 8 for `:core` / `:android`, Java 17 for bridges). Includes all APIs marked *`1.2.3`* / *`main`* below.
> - **Already published on Maven Central (`1.2.0`)**: `meguviz-drawable-core`, `meguviz-drawable-android`, `meguviz-drawable-compose`, `meguviz-drawable-meguviz-android`, `meguviz-drawable-meguviz-ui` (aligned by `io.github.jichuo1.meguviz:meguviz-bom:1.2.0`; Kotlin modules built with Kotlin `2.4.21` / metadata `2.4.0`, compatible with Kotlin `2.3+`). Until `1.2.3` is published to Maven Central, Central resolution uses `1.2.0` and does not include the `1.2.3` additions.

```kotlin
dependencies {
    implementation("io.github.jichuo1.meguviz:meguviz-drawable-android:1.2.3")
    // Or align to the already-published Maven Central 1.2.0 family BOM:
    // implementation(platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0"))
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-android")
}
```

## Create a View background

```java
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable;
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.Length;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;
import io.github.jichuo1.meguviz.drawable.model.StrokeSpec;

// Share immutable recipes as static constants; construct one RecipeDrawable per View.
private static final DrawingRecipe CARD = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(16)), FillSpec.solid(0xFFFFFFFF))
        .withStroke(new StrokeSpec(Length.dp(1), 0x1F000000));
// On main / next release, prefer the single-allocation 3-arg factory:
// DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(16)), FillSpec.solid(0xFFFFFFFF), new StrokeSpec(Length.dp(1), 0x1F000000))

view.setBackground(RecipeDrawable.forView(view, CARD));
```

`forView` reads the View's resource density once at creation. Create a new drawable when that density changes (e.g. display / foldable density switch), or let `rememberRecipePainter` / `UiSession.bindRecipeBackground` / `UiSession.bindRecipeForeground` track it automatically. `RecipeDrawable.getOutline` intentionally returns an empty outline to keep the 1.0.0 contract; on `main` / next release, use `RecipeRipples` when you want both ripple feedback and convex `Outline` / `clipToOutline` / elevation shadows.

## Choose a module

All published artifacts share groupId `io.github.jichuo1.meguviz` (`1.2.0` on Central, aligned by `meguviz-bom:1.2.0`):

| Scenario | Artifact | Min SDK / JVM | Java / Kotlin | Notes |
| --- | --- | --- | --- | --- |
| Pure Java recipes, compiled `StateMatcher`, `FlightCache`, `BindingScope` | `meguviz-drawable-core` | JVM 8+ | Java 8 | Zero third-party or Kotlin dependencies |
| Android `RecipeDrawable`, `ViewSlots`, `MainThreadPoster`, `BitmapWeigher`, `RecipeRipples` *(main)* | `meguviz-drawable-android` | API 21 | Java 8 | Pulls `core`; zero `kotlin-stdlib` |
| Jetpack Compose `rememberRecipePainter` / `DrawableState` | `meguviz-drawable-compose` | API 23 | Java 17 / Kotlin | Reuses `RecipeDrawable`; no second renderer |
| Bind drawable scopes to `MeguvizAndroid` lifecycle, resources & `BoundedMailbox` | `meguviz-drawable-meguviz-android` | API 27 | Java 17 | Requires `meguviz-android-runtime:1.2.0` |
| Exclusive `background` / `foreground` *(main)* recipes in `MeguvizUI` | `meguviz-drawable-meguviz-ui` | API 27 | Java 17 / Kotlin | Requires `meguviz-ui-core:1.2.0` |
| Scope-owned `LumenSurfaceBridge` & `LumenPrismBridge` *(main)* | `meguviz-drawable-lumen` *(source only)* | API 27 | Java 17 | Resolves Central `io.github.jichuo1:lumen-engine:1.6.6` via `-Pmeguviz.profile=bridges`; not yet on Central |

## Fast paths & anti-patterns

| Scenario | Avoid (legacy / verbose) | Prefer (fast path) |
| --- | --- | --- |
| Stroked recipe | `new DrawingRecipe(s, f, st, LayoutMetrics.unspecified())` or rebuilding per bind | Hoist immutable `DrawingRecipe` to `static final`; use `DrawingRecipe.of(s, f, st)` *(main)* (single alloc) |
| Preserving View padding (RTL-safe) | Saving `getPaddingLeft/Right` then `setPadding(...)` (breaks `paddingStart/End`) | `ViewSlots.setBackgroundPreservingPadding(view, bg)` *(main)* or `ViewSlots.background(view, PRESERVE_HOST)` |
| Ripple + `clipToOutline` / elevation | Hand-writing anonymous `RippleDrawable` subclasses overriding `getOutline` | `RecipeRipples.forView(view, recipe, rippleColor)` / `maskOnlyForView(...)` *(main)* |
| MeguvizUI background + foreground | Manual `SDK_INT >= 23` `view.foreground = ...` without cleanup or density tracking | `uiSession.bindRecipeBackground(ref)` + `uiSession.bindRecipeForeground(ref)` *(main; API < 23 no-op)* |
| MeguvizAndroid async frame install | Creating a new `MeguvizBinding` per update or raw `Handler.post` | Reuse one `MeguvizBinding` instance (same-epoch shared `BindingLease` + lock-free 2-slot work pool on `main`) |
| Shared raster cache & trim | Rendering on UI thread, ignoring `Status.READY`, or `close()` + recreate on trim | UI draw calls `peek(key)` (lock-free 0 B); check `Status.READY` synchronously; use `trimToWeight`/`clear` *(main)* |
| High-frequency state lookup | Calling `StateMatcher.matchIndex` in tight loops or per-call `HashMap` lookup | `RecipeDrawable` lazily caches via `StateMatcherCache.shared()`; standalone callers keep `StateMatcher.prepare(rules)` |
| View-keyed tracking maps | Storing `Drawable` / `Binding` in `WeakHashMap<View, ...>` (strong back-reference leak) | Own via `BindingScope` / `UiSession` / `LifecycleScope`, or wrap values in `WeakReference` |

## Docs & Examples

- [AI Integration & Migration Skill](.agents/skills/meguviz-drawable/SKILL.md) — module selection, API reference, fast paths and migration guide.
- [Quickstart](docs/engineering/QUICKSTART.md) · [Bridges](docs/engineering/BRIDGES.md) · [FlightCache](docs/engineering/FLIGHT_CACHE.md) · [StateMatcher](docs/engineering/STATE_MATCHER_PREPARED.md) · [Performance Guide](docs/engineering/PERFORMANCE_GUIDE.md) · [Status](docs/engineering/STATUS.md) · [Release](docs/engineering/RELEASE.md)
- [Android example](android/src/androidTest/java/io/github/jichuo1/meguviz/drawable/android/samples/AndroidQuickStartSample.java) · [Recipe examples](core/src/test/java/io/github/jichuo1/meguviz/drawable/samples/QuickStartSample.java)
- Released under the [AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict)](LICENSE) (`LicenseRef-AGPLNC-3.0-Strict`).
- Alternatively available under the optional [Apache 2.0-NC License](LICENSE-APACHENC) (`LicenseRef-Apache-2.0-NC`). Combined SPDX: `LicenseRef-AGPLNC-3.0-Strict OR LicenseRef-Apache-2.0-NC`.
