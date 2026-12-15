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
import gurux.dlms.deviceaccess.enums.ImageUpdateStage;
/** Immutable image progress estimate, excluding protocol overhead. */
public final class GXImageUpdateProgress {
/** Reported phase. */
private final ImageUpdateStage stage;
/** Reported phase.
 * @return captured value */
public ImageUpdateStage getStage() { return stage; }
/** Blocks sent or confirmed in this pass. */
private final int transferredBlocks;
/** Blocks sent or confirmed in this pass.
 * @return captured value */
public int getTransferredBlocks() { return transferredBlocks; }
/** Number of image blocks. */
private final int totalBlocks;
/** Number of image blocks.
 * @return captured value */
public int getTotalBlocks() { return totalBlocks; }
/** Estimated image bytes, capped at image length. */
private final long transferredBytes;
/** Estimated image bytes, capped at image length.
 * @return captured value */
public long getTransferredBytes() { return transferredBytes; }
/** Captures progress.
 *
 * @param stage reported phase
 *
 * @param transferred acknowledged blocks
 *
 * @param total total blocks
 *
 * @param bytes estimated image bytes
 */
GXImageUpdateProgress(ImageUpdateStage stage, int transferred, int total, long bytes) {
 this.stage = stage; transferredBlocks = transferred; totalBlocks = total; transferredBytes = bytes;
}
}
