// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.compose.test

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle

/** Device contracts for the Compose adapter, run with `adb shell am instrument -w -r`. */
class ComposeInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val checks = ComposeContract(this).run()
            result.putString("stream", "\nCOMPOSE PASS checks=$checks\n")
            result.putInt("checks", checks)
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", "\nCOMPOSE FAIL: $failure\n${android.util.Log.getStackTraceString(failure)}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
