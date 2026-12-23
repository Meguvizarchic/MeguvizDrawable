// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.spi;

/**
 * Well-known capability tokens a host can offer to providers. A provider lists
 * the tokens it needs in its descriptor; the registry compares them with the
 * host's declared set and reports a named, explainable "unsupported" instead of
 * running a provider on a backend that cannot honor it.
 */
public final class ShapeCapabilities {
    /** The consuming drawable renders through the software Canvas path. */
    public static final String CANVAS_SOFTWARE = "meguviz.drawable.canvas-software";

    private ShapeCapabilities() {}
}
