// --------------------------------------------------------------------------
// Gurux Ltd
//
// Copyright (c) Gurux Ltd.
//
// This file is part of Gurux Device Framework.
//
// Commit: $Format:%H$
// Date:   $Format:%cI$
//
// This software is available under either of the following licenses:
//
// 1. GNU General Public License, version 2 only (GPL-2.0-only).
//    See the LICENSE file included with this distribution.
//
// 2. A commercial license granted by Gurux Ltd under a separate written
//    agreement. Use under this option requires a valid commercial license
//    and is governed by the terms of that agreement.
//
// If you have not obtained a commercial license from Gurux Ltd,
// use of this software is governed by GPL-2.0-only.
//
// Commercial licensing: https://www.gurux.fi/
//
// SPDX-License-Identifier: GPL-2.0-only OR LicenseRef-Gurux-Commercial
// --------------------------------------------------------------------------

package gurux.dlms.deviceaccess;

/** Configures optical media independently of concrete serial implementations. */
@FunctionalInterface
public interface GXModeEHandler {
    /** Executes a bounded optical operation without invoking reader methods.
     * @param media host transport
     * @param operation transport operation
     * @param baudRate requested speed, or zero for disconnect
     * @param cancellation active cancellation
     * @return a stage completing with {@code null} when the requested transport operation is finished;
     *         failures complete the stage exceptionally and fail the owning reader operation
     * @throws Exception if setup fails */
    java.util.concurrent.CompletionStage<Void> apply(gurux.common.IGXAsyncMedia media,
            gurux.dlms.deviceaccess.enums.ModeEOperation operation, int baudRate,
            GXCancellationToken cancellation) throws Exception;
}
