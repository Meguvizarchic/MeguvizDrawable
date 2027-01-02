package io.github.jichuo1.meguviz.drawable.consumer;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;

import io.github.jichuo1.meguviz.drawable.android.BitmapWeigher;
import io.github.jichuo1.meguviz.drawable.android.DrawableMemoryPolicies;
import io.github.jichuo1.meguviz.drawable.android.MainThreadPoster;
import io.github.jichuo1.meguviz.drawable.android.OwnedDrawableWrapper;
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable;
import io.github.jichuo1.meguviz.drawable.android.RecipeRipples;
import io.github.jichuo1.meguviz.drawable.android.ViewSlots;
import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;
import io.github.jichuo1.meguviz.drawable.binding.RequestStamp;
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding;
import io.github.jichuo1.meguviz.drawable.cache.FlightCache;
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.LayoutMetrics;
import io.github.jichuo1.meguviz.drawable.model.Length;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;

import java.util.concurrent.Executor;

/**
 * Independently compiled against staged release artifacts, not source modules.
 * Exercises {@link RecipeDrawable}, {@link RecipeRipples}, {@link BindingScope},
 * {@link ViewSlots}, {@link OwnedDrawableWrapper}, {@link FlightCache}, {@link BitmapWeigher},
 * and {@link DrawableMemoryPolicies} under R8 minification while keeping runtime dependencies
 * strictly limited to {@code meguviz-drawable-core} and {@code meguviz-drawable-android}.
 */
public final class MainActivity extends Activity {
    private BindingScope scope;
    private FlightCache<String, Bitmap> cache;
    private AutoCloseable trimBinding;
    private FlightCache.Ticket<Bitmap> pendingTicket;
    private OwnedDrawableWrapper wrapper;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        final float density = getResources().getDisplayMetrics().density;
        final DrawingRecipe recipe = new DrawingRecipe(
                ShapeSpec.roundRect(Length.dp(16), Length.dp(12), Length.dp(8), Length.dp(4)),
                FillSpec.solid(Color.rgb(65, 105, 225)),
                null,
                LayoutMetrics.unspecified());

        View view = new View(this);
        scope = new BindingScope(1L);
        scope.bind(new BindingEnvironment(1L, 0L));

        SlotBinding<Drawable> backgroundSlot = scope.slot("background", ViewSlots.background(view), null);
        RippleDrawable ripple = RecipeRipples.forView(view, recipe, 0x33000000);
        wrapper = new OwnedDrawableWrapper(ripple);
        wrapper.setAlpha(255);
        wrapper.setHotspot(8f, 8f);
        RequestStamp stamp = scope.begin("background");
        scope.commit(stamp, wrapper, value -> backgroundSlot.install(null, value), OwnedDrawableWrapper::close);

        if (Build.VERSION.SDK_INT >= 23) {
            SlotBinding<Drawable> foregroundSlot = scope.slot("foreground", ViewSlots.foreground(view), null);
            foregroundSlot.install(null, RecipeRipples.maskOnly(recipe.shape(), density, 0x22000000));
        }

        long budgetBytes = DrawableMemoryPolicies.recommendedCacheWeightBytes(this);
        Executor directWorker = Runnable::run;
        cache = FlightCache.<String, Bitmap>builder(directWorker, new MainThreadPoster())
                .maxEntries(16)
                .maxWeight(budgetBytes)
                .weigher(BitmapWeigher.INSTANCE)
                .build();
        trimBinding = DrawableMemoryPolicies.bindTrimCallbacks(this, cache);
        pendingTicket = cache.request(
                "hero-tile",
                (key, cancellation) -> Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
                new FlightCache.Subscriber<Bitmap>() {
                    @Override public boolean isCurrent() { return scope != null && !isFinishing(); }
                    @Override public void onReady(Bitmap value) { view.setTag(value); }
                    @Override public void onFailed(Throwable failure) { }
                });
        if (cache.peek("hero-tile") != null) {
            cache.trimToWeight(budgetBytes / 2L);
        }

        setContentView(view);
    }

    @Override protected void onDestroy() {
        if (pendingTicket != null) {
            pendingTicket.cancel();
            pendingTicket = null;
        }
        if (trimBinding != null) {
            try {
                trimBinding.close();
            } catch (Exception ignored) {
            }
            trimBinding = null;
        }
        if (cache != null) {
            cache.close();
            cache = null;
        }
        if (scope != null) {
            scope.close();
            scope = null;
        }
        if (wrapper != null) {
            wrapper.close();
            wrapper = null;
        }
        super.onDestroy();
    }
}
