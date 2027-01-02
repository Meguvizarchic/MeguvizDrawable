<div align="center">
<img src="docs/brand/MeguvizDrawable.svg" width="96" height="96" alt="MeguvizDrawable">

# MeguvizDrawable

**Reusable drawing recipes for Android Drawable and Jetpack Compose**

[Maven Central](https://central.sonatype.com/artifact/io.github.jichuo1.meguviz/meguviz-drawable-android) · [AI Integration & Migration Skill](.agents/skills/meguviz-drawable/SKILL.md) · [Quick start](#create-a-view-background) · [Fast paths](#fast-paths--anti-patterns) · [License](LICENSE)

</div>

Define a shape, fill, gradient or stroke as an immutable Java recipe. Use the same recipe for an Android `Drawable` or a Compose painter. Recipes are safe to share across threads and Views; each View gets its own drawable.

## Install

Enable `google()` and `mavenCentral()` in your Gradle repositories (no JitPack required). Android modules require `compileSdk` 37 or newer; `:core` and `:android` stay pure Java 8 with zero `kotlin-stdlib` dependency. On `1.2.3`, `:core` embeds `META-INF/proguard/meguviz-drawable-core.pro` and `:android` / `:meguviz-android` ship `consumer-rules.pro` for out-of-the-box R8 protection.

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
// On 1.2.3, prefer the single-allocation 3-arg factory (and ShapeSpec.roundRect(tl, tr, br, bl) for 4 corners):
// DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(16)), FillSpec.solid(0xFFFFFFFF), new StrokeSpec(Length.dp(1), 0x1F000000))

view.setBackground(RecipeDrawable.forView(view, CARD));
```

`forView` reads the View's resource density once at creation. Create a new drawable when that density changes (e.g. display / foldable density switch), or let `rememberRecipePainter` / `UiSession.bindRecipeBackground` / `UiSession.bindRecipeForeground` track it automatically. `RecipeDrawable.getOutline` intentionally returns an empty outline to keep the 1.0.0 contract; on `1.2.3`, use `RecipeRipples` when you want both ripple feedback and convex `Outline` / `clipToOutline` / elevation shadows (with API 30+ `Outline.setPath` support for asymmetric rounded rectangles).

## Choose a module

All published artifacts share groupId `io.github.jichuo1.meguviz` (`1.2.0` on Central, aligned by `meguviz-bom:1.2.0`; repository working tree is at `1.2.3` with 6-module `centralBundle` support):

| Scenario | Artifact | Min SDK / JVM | Java / Kotlin | Notes |
| --- | --- | --- | --- | --- |
| Pure Java recipes (`ShapeSpec.roundRect` 4-arg *(main)*), `StateMatcher` / `StateMatcherCache` (0-alloc hit probe + `trimToWeight` *(main)*), `FlightCache` (fatal `Error` propagation, terminal `Ticket.owner` unpinning, shrink *(main)*), `BindingScope` | `meguviz-drawable-core` | JVM 8+ | Java 8 | Zero third-party or Kotlin dependencies; ships `META-INF/proguard/meguviz-drawable-core.pro` |
| Android `RecipeDrawable` (17–64 IDs shared bitmask promotion *(main)*), `ViewSlots` (1-arg `background(view)` *(main)*), `MainThreadPoster`, `BitmapWeigher` (API 34+ Ultra HDR `Gainmap` *(main)*), `DrawableMemoryPolicies` *(main)*, `RecipeRipples` *(main)* | `meguviz-drawable-android` | API 21 | Java 8 | Pulls `core`; zero `kotlin-stdlib`; ships `consumer-rules.pro` |
| Jetpack Compose `rememberRecipePainter` / `DrawableState` (`copy` + static 128-entry table *(main)*) | `meguviz-drawable-compose` | API 23 | Java 17 / Kotlin | Reuses `RecipeDrawable`; no second renderer |
| Bind drawable scopes to `MeguvizAndroid` lifecycle, resources & `BoundedMailbox` (3-arg `MeguvizBinding.create` *(main)*) | `meguviz-drawable-meguviz-android` | API 27 | Java 17 | Requires `meguviz-android-runtime:1.2.0`; ships `consumer-rules.pro` |
| Exclusive `background` / `foreground` *(main)* recipes in `MeguvizUI` (fail-fast `opticalInsets` check *(main)*) | `meguviz-drawable-meguviz-ui` | API 27 | Java 17 / Kotlin | Requires `meguviz-ui-core:1.2.0` |
| Scope-owned `LumenSurfaceBridge` & `LumenPrismBridge` *(main)* | `meguviz-drawable-lumen` *(included in 1.2.3 6-module bundle)* | API 27 | Java 17 | Resolves Central `io.github.jichuo1:lumen-engine:1.6.6` via `-Pmeguviz.profile=bridges`; not yet on Central |

## Fast paths & anti-patterns

| Scenario | Avoid (legacy / verbose) | Prefer (fast path) |
| --- | --- | --- |
| Stroked & 4-corner recipe | `new DrawingRecipe(s, f, st, LayoutMetrics.unspecified())`, 8-arg corner arrays for circular corners, or rebuilding per bind | Hoist immutable `DrawingRecipe` to `static final`; use `DrawingRecipe.of(s, f, st)` & `ShapeSpec.roundRect(tl, tr, br, bl)` *(main)* (collapses to uniform when equal) |
| Preserving View padding (RTL-safe) | Saving `getPaddingLeft/Right` then `setPadding(...)` (breaks `paddingStart/End`) | `ViewSlots.setBackgroundPreservingPadding(view, bg)` or `ViewSlots.background(view)` *(main; defaults to `PRESERVE_HOST`)* |
| Ripple + `clipToOutline` / elevation | Hand-writing anonymous `RippleDrawable` subclasses overriding `getOutline` | `RecipeRipples.forView(view, recipe, rippleColor)` / `maskOnlyForView(...)` *(main; 32-slot lock-free mask cache, API 30+ asymmetric `Outline.setPath`, transparent `STATEFUL_SOLID` alpha `0f`)* |
| MeguvizUI background + foreground | Manual `SDK_INT >= 23` `view.foreground = ...` without cleanup or density tracking | `uiSession.bindRecipeBackground(ref)` + `uiSession.bindRecipeForeground(ref)` *(main; synchronous `opticalInsets` validation on `submit()`)* |
| MeguvizAndroid async frame install | Creating a new `MeguvizBinding` per update or raw `Handler.post` | Reuse one `MeguvizBinding` instance via 2-arg `create(lifecycle, resources)` or 3-arg `create(lifecycle, resources, mailbox)` *(main; same-epoch shared `BindingLease` + lock-free 2-slot work pool)* |
| Shared raster cache & trim | Rendering on UI thread, ignoring `Status.READY`, hand-guessing byte budgets, or `close()` + recreate on trim | UI draw calls `peek(key)` (lock-free 0 B); check `Status.READY` synchronously; size via `DrawableMemoryPolicies.recommendedCacheWeightBytes(context)` + `BitmapWeigher.INSTANCE` (API 34+ Gainmap); bind `DrawableMemoryPolicies.bindTrimCallbacks(context, cache)` *(main)* |
| High-frequency state lookup | Calling `StateMatcher.matchIndex` in tight loops or per-call `HashMap` lookup | `RecipeDrawable` lazily caches via 0-alloc `StateMatcherCache.shared()` and auto-promotes 17–64 IDs to a `ConstantState`-shared bitmask matcher *(main)*; standalone callers keep `StateMatcher.prepare(rules)` |
| Compose state updates | Rebuilding `DrawableState` manually or calling `stateSet` inside draw loops | Use `state.copy(...)` *(main; returns `this` when unchanged)*; `RecipePainter` reads the static 128-entry table directly without allocation |
| View-keyed tracking maps | Storing `Drawable` / `Binding` in `WeakHashMap<View, ...>` (strong back-reference leak) | Own via `BindingScope` / `UiSession` / `LifecycleScope`, or wrap values in `WeakReference` |

## Docs & Examples

- [AI Integration & Migration Skill](.agents/skills/meguviz-drawable/SKILL.md) — module selection, API reference, fast paths and migration guide.
- [Quickstart](docs/engineering/QUICKSTART.md) · [Bridges](docs/engineering/BRIDGES.md) · [FlightCache](docs/engineering/FLIGHT_CACHE.md) · [StateMatcher](docs/engineering/STATE_MATCHER_PREPARED.md) · [Performance Guide](docs/engineering/PERFORMANCE_GUIDE.md) · [Status](docs/engineering/STATUS.md) · [Release](docs/engineering/RELEASE.md)
- [Android example](android/src/androidTest/java/io/github/jichuo1/meguviz/drawable/android/samples/AndroidQuickStartSample.java) · [Recipe examples](core/src/test/java/io/github/jichuo1/meguviz/drawable/samples/QuickStartSample.java)
- Released under the [AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict)](LICENSE) (`LicenseRef-AGPLNC-3.0-Strict`).
- Alternatively available under the optional [Apache 2.0-NC License](LICENSE-APACHENC) (`LicenseRef-Apache-2.0-NC`). Combined SPDX: `LicenseRef-AGPLNC-3.0-Strict OR LicenseRef-Apache-2.0-NC`.
