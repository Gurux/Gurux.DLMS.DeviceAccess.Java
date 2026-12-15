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
public final class GXDLMSConnectOptions {
    /** Positive setup packet and open timeout in milliseconds. */
    private int waitTime = 5000;
    /** Attempts for explicitly rejected setup packets. */
    private int retryCount = 3;
    /** Delay before optical identification in milliseconds. */
    private int opticalHeadInitialDelay = 1000;
    /** Delay after optical acknowledgement in milliseconds. */
    private int opticalHeadSwitchDelay = 200;
    /** Delay after switching optical speed in milliseconds. */
    private int opticalHeadReadyDelay = 800;
    /** Positive optional optical echo timeout in milliseconds. */
    private int opticalHeadEchoWaitTime = 2000;
    /** Positive invalid optical reply drain timeout in milliseconds. */
    private int opticalHeadInvalidResponseWaitTime = 100;
    /** Optional public invocation-counter logical name. */
    private String invocationCounter = null;
    /** Whether pre-established sessions skip SNRM. */
    private boolean ignoreSnrmWithPreEstablished = false;
    /** Whether connect discovers a missing association view. */
    private boolean readAssociationView = true;
    /** Creates default settings. */
    public GXDLMSConnectOptions() { }
    /** Copies settings without owning callbacks.
     * @param source settings to snapshot
     * @throws NullPointerException if the source is null */
    public GXDLMSConnectOptions(GXDLMSConnectOptions source) {
        this.waitTime = source.waitTime;
        this.retryCount = source.retryCount;
        this.opticalHeadInitialDelay = source.opticalHeadInitialDelay;
        this.opticalHeadSwitchDelay = source.opticalHeadSwitchDelay;
        this.opticalHeadReadyDelay = source.opticalHeadReadyDelay;
        this.opticalHeadEchoWaitTime = source.opticalHeadEchoWaitTime;
        this.opticalHeadInvalidResponseWaitTime = source.opticalHeadInvalidResponseWaitTime;
        this.invocationCounter = source.invocationCounter;
        this.ignoreSnrmWithPreEstablished = source.ignoreSnrmWithPreEstablished;
        this.readAssociationView = source.readAssociationView;
    }
    /** Positive setup packet and open timeout in milliseconds.
     * @return configured value */
    public int getWaitTime() { return waitTime; }
    /** Positive setup packet and open timeout in milliseconds.
     * @param value new setting */
    public void setWaitTime(int value) { waitTime = value; }
    /** Attempts for explicitly rejected setup packets.
     * @return configured value */
    public int getRetryCount() { return retryCount; }
    /** Attempts for explicitly rejected setup packets.
     * @param value new setting */
    public void setRetryCount(int value) { retryCount = value; }
    /** Delay before optical identification in milliseconds.
     * @return configured value */
    public int getOpticalHeadInitialDelay() { return opticalHeadInitialDelay; }
    /** Delay before optical identification in milliseconds.
     * @param value new setting */
    public void setOpticalHeadInitialDelay(int value) { opticalHeadInitialDelay = value; }
    /** Delay after optical acknowledgement in milliseconds.
     * @return configured value */
    public int getOpticalHeadSwitchDelay() { return opticalHeadSwitchDelay; }
    /** Delay after optical acknowledgement in milliseconds.
     * @param value new setting */
    public void setOpticalHeadSwitchDelay(int value) { opticalHeadSwitchDelay = value; }
    /** Delay after switching optical speed in milliseconds.
     * @return configured value */
    public int getOpticalHeadReadyDelay() { return opticalHeadReadyDelay; }
    /** Delay after switching optical speed in milliseconds.
     * @param value new setting */
    public void setOpticalHeadReadyDelay(int value) { opticalHeadReadyDelay = value; }
    /** Positive optional optical echo timeout in milliseconds.
     * @return configured value */
    public int getOpticalHeadEchoWaitTime() { return opticalHeadEchoWaitTime; }
    /** Positive optional optical echo timeout in milliseconds.
     * @param value new setting */
    public void setOpticalHeadEchoWaitTime(int value) { opticalHeadEchoWaitTime = value; }
    /** Positive invalid optical reply drain timeout in milliseconds.
     * @return configured value */
    public int getOpticalHeadInvalidResponseWaitTime() { return opticalHeadInvalidResponseWaitTime; }
    /** Positive invalid optical reply drain timeout in milliseconds.
     * @param value new setting */
    public void setOpticalHeadInvalidResponseWaitTime(int value) { opticalHeadInvalidResponseWaitTime = value; }
    /** Optional public invocation-counter logical name.
     * @return configured value */
    public String getInvocationCounter() { return invocationCounter; }
    /** Optional public invocation-counter logical name.
     * @param value new setting */
    public void setInvocationCounter(String value) { invocationCounter = value; }
    /** Whether pre-established sessions skip SNRM.
     * @return configured value */
    public boolean isIgnoreSnrmWithPreEstablished() { return ignoreSnrmWithPreEstablished; }
    /** Whether pre-established sessions skip SNRM.
     * @param value new setting */
    public void setIgnoreSnrmWithPreEstablished(boolean value) { ignoreSnrmWithPreEstablished = value; }
    /** Returns whether a pre-established association skips SNRM negotiation.
     * @return true when link negotiation is skipped for a pre-established association
     * @deprecated Use {@link #isIgnoreSnrmWithPreEstablished()} instead. */
    @Deprecated
    public boolean isIgnoreSNRMWithPreEstablished() { return isIgnoreSnrmWithPreEstablished(); }
    /** Sets whether a pre-established association skips SNRM negotiation.
     * @param value true to skip link negotiation for a pre-established association
     * @deprecated Use {@link #setIgnoreSnrmWithPreEstablished(boolean)} instead. */
    @Deprecated
    public void setIgnoreSNRMWithPreEstablished(boolean value) { setIgnoreSnrmWithPreEstablished(value); }
    /** Whether connect discovers a missing association view.
     * @return configured value */
    public boolean isReadAssociationView() { return readAssociationView; }
    /** Whether connect discovers a missing association view.
     * @param value new setting */
    public void setReadAssociationView(boolean value) { readAssociationView = value; }
    /** Rejects invalid configuration.
     * @throws IllegalArgumentException if settings are invalid */
    void validate() {
        if (waitTime <= 0 || retryCount <= 0) {
            throw new IllegalArgumentException(Messages.get("InvalidOptions"));
        }
        if (opticalHeadInitialDelay < 0 || opticalHeadSwitchDelay < 0 || opticalHeadReadyDelay < 0
                || opticalHeadEchoWaitTime <= 0 || opticalHeadInvalidResponseWaitTime <= 0) {
            throw new IllegalArgumentException(Messages.get("InvalidOptions"));
        }
    }
}
