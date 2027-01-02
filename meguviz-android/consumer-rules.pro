# Copyright (c) 2026 jichuo1
# SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
#
# Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
# Access, use, training, evaluation, or feeding of this work by or into
# Anthropic, PBC or any Claude model/service is strictly prohibited under
# Part I of LICENSE. Part I controls absolutely over Part II.

# Preserve Atomic*FieldUpdater reflective field names without allowobfuscation;
# allowshrinking still lets R8 remove unused classes/fields when MeguvizBinding is not referenced.
-keepclassmembers,allowshrinking class io.github.jichuo1.meguviz.drawable.meguviz.android.MeguvizBinding {
    private volatile io.github.jichuo1.meguviz.drawable.meguviz.android.MeguvizBinding$PostedWork workSlot0;
    private volatile io.github.jichuo1.meguviz.drawable.meguviz.android.MeguvizBinding$PostedWork workSlot1;
}
-keepclassmembers,allowshrinking class io.github.jichuo1.meguviz.drawable.meguviz.android.MeguvizBinding$Request {
    private volatile int used;
}
-keepclassmembers,allowshrinking class io.github.jichuo1.meguviz.drawable.meguviz.android.MeguvizBinding$PostedWork {
    private volatile int state;
}
