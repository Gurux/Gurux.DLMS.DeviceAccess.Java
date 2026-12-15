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

import gurux.compression.GXV44Decoder;
import gurux.compression.GXV44Encoder;
import gurux.dlms.compression.GXCompressionArgs;
import gurux.dlms.compression.IGXCompressionNotifier;
import gurux.dlms.compression.enums.CompressionOperation;
import gurux.dlms.enums.Authentication;
import gurux.dlms.enums.InterfaceType;
import gurux.dlms.secure.GXDLMSSecureClient;
import java.io.IOException;
import java.io.UncheckedIOException;

/** Secure client providing V.44 for protected DLMS messages. */
public class GXDeviceAccessClient extends GXDLMSSecureClient implements IGXCompressionNotifier {
    /** Creates a client with the standard secure client defaults. */
    public GXDeviceAccessClient() {
        super();
    }

    /** Creates a client with the selected referencing mode.
     * @param logicalName true for logical name referencing */
    public GXDeviceAccessClient(boolean logicalName) {
        super(logicalName);
    }

    /** Creates a client with explicit association settings.
     * @param logicalName true for logical name referencing
     * @param clientAddress client address
     * @param serverAddress meter address
     * @param authentication authentication mechanism
     * @param password authentication password
     * @param type transport framing */
    public GXDeviceAccessClient(boolean logicalName, int clientAddress, int serverAddress,
            Authentication authentication, String password, InterfaceType type) {
        super(logicalName, clientAddress, serverAddress, authentication, password, type);
    }

    /** Processes each message with an independent V.44 dictionary.
     * @param args operation, input and output buffers */
    @Override
    public void onCompression(GXCompressionArgs args) {
        if (args.getOperation() == CompressionOperation.COMPRESS) {
            args.setOutputData(new GXV44Encoder().compress(args.getInputData()));
        } else {
            try {
                args.setOutputData(new GXV44Decoder().decompress(args.getInputData()));
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot decompress V.44 message", ex);
            }
        }
    }
}
