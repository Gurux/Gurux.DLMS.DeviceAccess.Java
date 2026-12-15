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

/** Mutable configuration snapshotted by the reader. */
public final class GXDLMSReaderOptions {
    /** Positive complete-packet timeout in milliseconds. */
    private int waitTime = 5000;
    /** Total attempts for explicit rejection; timeouts are never retried. */
    private int retryCount = 3;
    /** Total HTTP deadline including response body. */
    private java.time.Duration certificateServiceTimeout = java.time.Duration.ofSeconds(100);
    /** Maximum JSON response size in bytes. */
    private int certificateServiceMaxResponseBytes = 1048576;
    /** Minimum request spacing in milliseconds. */
    private int frameDelay = 0;
    /** Text diagnostic level. */
    private gurux.common.enums.TraceLevel traceLevel = gurux.common.enums.TraceLevel.OFF;
    /** Synchronous initializer replacing optical negotiation. */
    private java.util.function.Consumer<GXCancellationToken> initializeMedia = null;
    /** Asynchronous initializer replacing optical negotiation. */
    private GXAsyncInitializer initializeMediaAsync = null;
    /** Whether a discovered association view was supplied. */
    private boolean associationViewLoaded = false;
    /** Whether to enforce local COSEM permissions. */
    private boolean checkAccessRights = true;
    /** Creates default settings. */
    public GXDLMSReaderOptions() { }
    /** Copies settings without owning callbacks.
     * @param source settings to snapshot
     * @throws NullPointerException if the source is null */
    public GXDLMSReaderOptions(GXDLMSReaderOptions source) {
        this.waitTime = source.waitTime;
        this.retryCount = source.retryCount;
        this.certificateServiceTimeout = source.certificateServiceTimeout;
        this.certificateServiceMaxResponseBytes = source.certificateServiceMaxResponseBytes;
        this.frameDelay = source.frameDelay;
        this.traceLevel = source.traceLevel;
        this.initializeMedia = source.initializeMedia;
        this.initializeMediaAsync = source.initializeMediaAsync;
        this.associationViewLoaded = source.associationViewLoaded;
        this.checkAccessRights = source.checkAccessRights;
    }
    /** Positive complete-packet timeout in milliseconds.
     * @return configured value */
    public int getWaitTime() { return waitTime; }
    /** Positive complete-packet timeout in milliseconds.
     * @param value new setting */
    public void setWaitTime(int value) { waitTime = value; }
    /** Total attempts for explicit rejection; timeouts are never retried.
     * @return configured value */
    public int getRetryCount() { return retryCount; }
    /** Total attempts for explicit rejection; timeouts are never retried.
     * @param value new setting */
    public void setRetryCount(int value) { retryCount = value; }
    /** Total HTTP deadline including response body.
     * @return configured value */
    public java.time.Duration getCertificateServiceTimeout() { return certificateServiceTimeout; }
    /** Total HTTP deadline including response body.
     * @param value new setting */
    public void setCertificateServiceTimeout(java.time.Duration value) { certificateServiceTimeout = value; }
    /** Maximum JSON response size in bytes.
     * @return configured value */
    public int getCertificateServiceMaxResponseBytes() { return certificateServiceMaxResponseBytes; }
    /** Maximum JSON response size in bytes.
     * @param value new setting */
    public void setCertificateServiceMaxResponseBytes(int value) { certificateServiceMaxResponseBytes = value; }
    /** Minimum request spacing in milliseconds.
     * @return configured value */
    public int getFrameDelay() { return frameDelay; }
    /** Minimum request spacing in milliseconds.
     * @param value new setting */
    public void setFrameDelay(int value) { frameDelay = value; }
    /** Text diagnostic level.
     * @return configured value */
    public gurux.common.enums.TraceLevel getTraceLevel() { return traceLevel; }
    /** Text diagnostic level.
     * @param value new setting */
    public void setTraceLevel(gurux.common.enums.TraceLevel value) { traceLevel = value; }
    /** Synchronous initializer replacing optical negotiation.
     * @return configured value */
    public java.util.function.Consumer<GXCancellationToken> getInitializeMedia() { return initializeMedia; }
    /** Synchronous initializer replacing optical negotiation.
     * @param value new setting */
    public void setInitializeMedia(java.util.function.Consumer<GXCancellationToken> value) { initializeMedia = value; }
    /** Asynchronous initializer replacing optical negotiation.
     * @return configured value */
    public GXAsyncInitializer getInitializeMediaAsync() { return initializeMediaAsync; }
    /** Asynchronous initializer replacing optical negotiation.
     * @param value new setting */
    public void setInitializeMediaAsync(GXAsyncInitializer value) { initializeMediaAsync = value; }
    /** Whether a discovered association view was supplied.
     * @return configured value */
    public boolean isAssociationViewLoaded() { return associationViewLoaded; }
    /** Whether a discovered association view was supplied.
     * @param value new setting */
    public void setAssociationViewLoaded(boolean value) { associationViewLoaded = value; }
    /** Whether to enforce local COSEM permissions.
     * @return configured value */
    public boolean isCheckAccessRights() { return checkAccessRights; }
    /** Whether to enforce local COSEM permissions.
     * @param value new setting */
    public void setCheckAccessRights(boolean value) { checkAccessRights = value; }
    /** Rejects invalid configuration.
     * @throws IllegalArgumentException if settings are invalid */
    void validate() {
        if (waitTime <= 0 || retryCount <= 0) {
            throw new IllegalArgumentException(Messages.get("InvalidOptions"));
        }
        if (frameDelay < 0 || certificateServiceTimeout == null || certificateServiceTimeout.isNegative()
                || certificateServiceTimeout.isZero() || certificateServiceTimeout.toMillis() > 4294967294L
                || certificateServiceMaxResponseBytes <= 0 || traceLevel == null
                || (initializeMedia != null && initializeMediaAsync != null)) {
            throw new IllegalArgumentException(Messages.get("InvalidOptions"));
        }
    }
}
