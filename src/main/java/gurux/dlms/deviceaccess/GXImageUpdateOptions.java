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
import java.time.Duration;
import java.util.function.Consumer;
/** Firmware settings. Configure before use; do not modify during an update. */
public final class GXImageUpdateOptions {
/** Maximum phase deadline supported by the source timer contract: 4,294,967,294 milliseconds (about 49.7 days). */
private static final Duration MAX_PHASE_TIMEOUT = Duration.ofMillis(4294967294L);
/** Creates default firmware settings. */
public GXImageUpdateOptions() { }
/** Copies update settings without owning the host callback.
 * @param source settings to snapshot
 * @throws NullPointerException if the source is null */
public GXImageUpdateOptions(GXImageUpdateOptions source) {
 verify = source.verify;
 activate = source.activate;
 resume = source.resume;
 reconnectAfterActivation = source.reconnectAfterActivation;
 pollInterval = source.pollInterval;
 verificationTimeout = source.verificationTimeout;
 activationTimeout = source.activationTimeout;
 maxBlockTransferRetries = source.maxBlockTransferRetries;
 onProgress = source.onProgress;
}
/** Whether to verify after all blocks are confirmed; defaults to true. */
private boolean verify = true;
/** Gets whether to verify after all blocks are confirmed; defaults to true.
 * @return current setting */
public boolean isVerify() { return verify; }
/** Sets whether to verify after all blocks are confirmed; defaults to true.
 * @param value new setting */
public void setVerify(boolean value) { verify = value; }
/** Whether to activate and await meter confirmation; defaults to true and requires verified matching metadata. */
private boolean activate = true;
/** Gets whether to activate and await meter confirmation; defaults to true and requires verified matching metadata.
 * @return current setting */
public boolean isActivate() { return activate; }
/** Sets whether to activate and await meter confirmation; defaults to true and requires verified matching metadata.
 * @param value new setting */
public void setActivate(boolean value) { activate = value; }
/** Whether to reuse only an initiated transfer with matching identifier and size; defaults to false. */
private boolean resume = false;
/** Gets whether to reuse only an initiated transfer with matching identifier and size; defaults to false.
 * @return current setting */
public boolean isResume() { return resume; }
/** Sets whether to reuse only an initiated transfer with matching identifier and size; defaults to false.
 * @param value new setting */
public void setResume(boolean value) { resume = value; }
/** Whether to reconnect after activation transport loss without repeating the activation action; defaults to true. */
private boolean reconnectAfterActivation = true;
/** Gets whether to reconnect after activation transport loss without repeating the activation action; defaults to true.
 * @return current setting */
public boolean isReconnectAfterActivation() { return reconnectAfterActivation; }
/** Sets whether to reconnect after activation transport loss without repeating the activation action; defaults to true.
 * @param value new setting */
public void setReconnectAfterActivation(boolean value) { reconnectAfterActivation = value; }
/** Positive delay between status reads, rounded up to milliseconds; defaults to one second. */
private Duration pollInterval = Duration.ofSeconds(1);
/** Gets positive delay between status reads, rounded up to milliseconds; defaults to one second.
 * @return current setting */
public Duration getPollInterval() { return pollInterval; }
/** Sets positive delay between status reads, rounded up to milliseconds; defaults to one second.
 * @param value new setting */
public void setPollInterval(Duration value) { pollInterval = value; }
/** Positive deadline covering the verification action and all status exchanges; defaults to thirty minutes and must not exceed 4,294,967,294 milliseconds (about 49.7 days). */
private Duration verificationTimeout = Duration.ofMinutes(30);
/** Gets positive deadline covering the verification action and all status exchanges; defaults to thirty minutes and must not exceed 4,294,967,294 milliseconds (about 49.7 days).
 * @return current setting */
public Duration getVerificationTimeout() { return verificationTimeout; }
/** Sets positive deadline covering the verification action and all status exchanges; defaults to thirty minutes and must not exceed 4,294,967,294 milliseconds (about 49.7 days).
 * @param value new setting */
public void setVerificationTimeout(Duration value) { verificationTimeout = value; }
/** Positive deadline covering activation, reconnects and confirmation; defaults to thirty minutes and must not exceed 4,294,967,294 milliseconds (about 49.7 days). */
private Duration activationTimeout = Duration.ofMinutes(30);
/** Gets positive deadline covering activation, reconnects and confirmation; defaults to thirty minutes and must not exceed 4,294,967,294 milliseconds (about 49.7 days).
 * @return current setting */
public Duration getActivationTimeout() { return activationTimeout; }
/** Sets positive deadline covering activation, reconnects and confirmation; defaults to thirty minutes and must not exceed 4,294,967,294 milliseconds (about 49.7 days).
 * @param value new setting */
public void setActivationTimeout(Duration value) { activationTimeout = value; }
/** Nonnegative number of additional passes that resend only unconfirmed blocks; defaults to three. */
private int maxBlockTransferRetries = 3;
/** Gets nonnegative number of additional passes that resend only unconfirmed blocks; defaults to three.
 * @return current setting */
public int getMaxBlockTransferRetries() { return maxBlockTransferRetries; }
/** Sets nonnegative number of additional passes that resend only unconfirmed blocks; defaults to three.
 * @param value new setting */
public void setMaxBlockTransferRetries(int value) { maxBlockTransferRetries = value; }
/** Synchronous progress observer, or null; exceptions are isolated and callbacks must not start another reader operation. */
private Consumer<GXImageUpdateProgress> onProgress = null;
/** Gets synchronous progress observer, or null; exceptions are isolated and callbacks must not start another reader operation.
 * @return current setting */
public Consumer<GXImageUpdateProgress> getOnProgress() { return onProgress; }
/** Sets synchronous progress observer, or null; exceptions are isolated and callbacks must not start another reader operation.
 * @param value new setting */
public void setOnProgress(Consumer<GXImageUpdateProgress> value) { onProgress = value; }
/** Validates durations and retry limits before communication.
 *
 * @throws IllegalArgumentException if a duration is null or nonpositive, polling exceeds integer milliseconds, a phase deadline exceeds 4,294,967,294 milliseconds, or retries are negative
 */
void validate() {
 if (pollInterval == null || pollInterval.isNegative() || pollInterval.isZero()
 || pollInterval.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0
 || verificationTimeout == null || verificationTimeout.isNegative() || verificationTimeout.isZero()
 || verificationTimeout.compareTo(MAX_PHASE_TIMEOUT) > 0
 || activationTimeout == null || activationTimeout.isNegative() || activationTimeout.isZero()
 || activationTimeout.compareTo(MAX_PHASE_TIMEOUT) > 0
 || maxBlockTransferRetries < 0) {
 throw new IllegalArgumentException(GXImageUpdater.message("invalidOptions"));
 }
}
}
