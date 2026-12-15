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

import gurux.dlms.enums.*;
import gurux.dlms.objects.GXDLMSObject;
import gurux.dlms.secure.GXDLMSSecureClient;
import java.util.Set;

/** Enforces legacy and association-version-three rights, including secured-message requirements. */
final class GXAccess {
    /** Prevents construction. */
    private GXAccess() { }
    /** Evaluates rights without relying on the dependency's permissive empty-bitmask fallback.
     * @param client session security configuration
     * @param target COSEM object
     * @param index one-based attribute or method index
     * @param operation zero for read, one for write, two for invoke
     * @return whether local rights permit the operation */
    static boolean allowed(GXDLMSSecureClient client, GXDLMSObject target, int index, int operation) {
        if (operation == 2) {
            Set<MethodAccessMode3> modes = target.getMethodAccess3(index);
            if (!modes.isEmpty()) {
                int bits = 0;
                for (MethodAccessMode3 mode : modes) { bits |= mode.getValue(); }
                return (bits & 1) != 0 && secured(client, bits);
            }
            MethodAccessMode legacy = target.getMethodAccess(index);
            return legacy == MethodAccessMode.ACCESS || legacy == MethodAccessMode.AUTHENTICATED_ACCESS
                    && client.getAuthentication() != Authentication.NONE;
        }
        Set<AccessMode3> modes = target.getAccess3(index);
        if (!modes.isEmpty()) {
            int bits = 0;
            for (AccessMode3 mode : modes) { bits |= mode.getValue(); }
            return (bits & (operation == 0 ? 1 : 2)) != 0 && secured(client, bits);
        }
        AccessMode mode = target.getAccess(index);
        return switch (mode) {
        case READ -> operation == 0;
        case WRITE -> operation == 1;
        case READ_WRITE -> true;
        case AUTHENTICATED_READ -> operation == 0 && client.getAuthentication() != Authentication.NONE;
        case AUTHENTICATED_WRITE -> operation == 1 && client.getAuthentication() != Authentication.NONE;
        case AUTHENTICATED_READ_WRITE -> client.getAuthentication() != Authentication.NONE;
        default -> false;
        };
    }
    /** Checks authentication, encryption and signing bits for request and response.
     * @param client configured secure client
     * @param bits access bitmask
     * @return whether the configured security satisfies all flags */
    private static boolean secured(GXDLMSSecureClient client, int bits) {
        int security = client.getCiphering().getSecurity().getValue();
        return ((bits & (4 | 32)) == 0 || (security & Security.AUTHENTICATION.getValue()) != 0)
                && ((bits & (8 | 64)) == 0 || (security & Security.ENCRYPTION.getValue()) != 0)
                && ((bits & (16 | 128)) == 0 || client.getCiphering().getSigning() == Signing.GENERAL_SIGNING);
    }
}
