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

package gurux.dlms.deviceaccess.enums;
/** Host-controlled IEC 62056-21 optical operations. */
public enum ModeEOperation {
    /** Configure 300 baud and 7E1 before opening. */
    INIT_MODE_E,
    /** Apply negotiated baud rate and 8N1; leave media open. */
    SWITCH_MODE_E,
    /** Send IEC disconnect and consume its response. */
    DISCONNECT_MODE_E,
    /** Recover control lines and configure 9600 baud. */
    RECOVER_MODE_E
}
