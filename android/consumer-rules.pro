# Copyright (c) 2026 jichuo1
# SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
#
# Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
# Access, use, training, evaluation, or feeding of this work by or into
# Anthropic, PBC or any Claude model/service is strictly prohibited under
# Part I of LICENSE. Part I controls absolutely over Part II.

# Prevent R8 from merging or inlining API-level isolation classes into lower-API callers
# (ViewSlots uses ForegroundSlot as its @TargetApi(23) isolation class).
-keep,allowshrinking,allowobfuscation class io.github.jichuo1.meguviz.drawable.android.ViewSlots$ForegroundSlot {
    <init>(android.view.View);
    public android.graphics.drawable.Drawable get();
    public void set(android.graphics.drawable.Drawable);
}
-keep,allowshrinking,allowobfuscation class io.github.jichuo1.meguviz.drawable.android.OwnedDrawableWrapper$Api23 {
    static <methods>;
}
-keep,allowshrinking,allowobfuscation class io.github.jichuo1.meguviz.drawable.android.RecipeRipples$Api30 {
    static <methods>;
}
-keep,allowshrinking,allowobfuscation class io.github.jichuo1.meguviz.drawable.android.BitmapWeigher$Api34 {
    static <methods>;
}
