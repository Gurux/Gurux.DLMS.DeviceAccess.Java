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

import java.time.Instant;
/** Immutable packet observation with defensive copies and UTC time. */
public final class GXPacketTrace {
    /** True for transmitted bytes. */
    private final boolean transmit;
    /** Captured bytes. */
    private final byte[] data;
    /** UTC capture time. */
    private final Instant timestamp;
    /** Captures a packet.
     * @param transmit true for transmit
     * @param data bytes to snapshot
     * @throws NullPointerException if the packet data is null */
    public GXPacketTrace(boolean transmit, byte[] data) {
        this.transmit = transmit;
        this.data = data.clone();
        timestamp = Instant.now();
    }
    /** Returns direction.
     * @return true for transmit */
    public boolean isTransmit() { return transmit; }
    /** Returns captured bytes.
     * @return independent byte array */
    public byte[] getData() { return data.clone(); }
    /** Returns UTC time.
     * @return capture instant */
    public Instant getTimestamp() { return timestamp; }
}
