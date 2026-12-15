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

import java.io.IOException;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.concurrent.TimeoutException;
import gurux.dlms.GXDLMSException;
import gurux.dlms.GXStructure;
import gurux.dlms.GXUInt32;
import gurux.dlms.enums.DataType;
import gurux.dlms.enums.ErrorCode;
import gurux.dlms.objects.GXDLMSImageTransfer;
import gurux.dlms.objects.GXDLMSImageActivateInfo;
import gurux.dlms.objects.enums.ImageTransferStatus;
import gurux.dlms.deviceaccess.enums.ImageUpdateStage;

/** Firmware workflow executed exclusively inside the reader session worker. */
final class GXImageUpdater {
 /** Prevents construction of the workflow utility. */
 private GXImageUpdater() { }
 /** Loads a localized firmware message.
  * @param key resource key
  * @param arguments message parameters
  * @return formatted message
  */
 static String message(String key, Object... arguments) {
  Locale locale = Locale.getDefault();
  return new MessageFormat(ResourceBundle.getBundle("gurux.dlms.deviceaccess.ImageUpdate", locale).getString(key), locale).format(arguments);
 }
 /** Transfers and optionally verifies and activates a firmware image. The caller must serialize the entire call on the reader worker.
  * @param reader owning reader
  * @param target meter image-transfer object
  * @param identifier exact nonempty image identifier
  * @param image nonempty firmware bytes
  * @param settings settings, or null for defaults
  * @param rights local permission-check override
  * @throws Exception on communication, cancellation, permission, deadline or meter failure
  */
 static void update(GXDLMSReader reader, GXDLMSImageTransfer target, byte[] identifier, byte[] image,
   GXImageUpdateOptions settings, Boolean rights) throws Exception {
  Objects.requireNonNull(target, message("targetRequired"));
  Objects.requireNonNull(identifier, message("identifierRequired"));
  Objects.requireNonNull(image, message("imageRequired"));
  if (identifier.length == 0 || image.length == 0) { throw new IllegalArgumentException(message("emptyImage")); }
  GXImageUpdateOptions options = settings == null ? new GXImageUpdateOptions() : settings;
  options.validate();
  for (int index : new int[] {2, 3, 5}) { reader.ensureAccess(target, index, rights, 0); }
  if (options.isVerify() || options.isActivate() || options.isResume()) { reader.ensureAccess(target, 6, rights, 0); }
  if (options.isActivate() || options.isResume()) { reader.ensureAccess(target, 7, rights, 0); }
  reader.ensureAccess(target, 1, rights, 2);
  reader.ensureAccess(target, 2, rights, 2);
  if (options.isVerify()) { reader.ensureAccess(target, 3, rights, 2); }
  if (options.isActivate()) { reader.ensureAccess(target, 4, rights, 2); }
  reader.read(target, 5, rights);
  if (!target.getImageTransferEnabled()) { throw new IllegalStateException(message("disabled")); }
  reader.read(target, 2, rights);
  long blockSize = target.getImageBlockSize();
  if (blockSize <= 0 || blockSize > Integer.MAX_VALUE) { throw new IllegalStateException(message("blockSize")); }
  int size = (int) blockSize;
  int blocks = (int) ((image.length + blockSize - 1) / blockSize);
  boolean resume = false;
  if (options.isResume()) {
   reader.read(target, 6, rights); reader.read(target, 7, rights);
   resume = target.getImageTransferStatus() == ImageTransferStatus.IMAGE_TRANSFER_INITIATED && matches(target, identifier, image.length);
  }
  report(options, ImageUpdateStage.INITIATING, 0, blocks, image.length, size);
  if (!resume) { reader.method(target, 1, c -> target.imageTransferInitiate(c, identifier, image.length), rights); }
  reader.read(target, 3, rights);
  for (int pass = 0; ; ++pass) {
   int transferred = count(target.getImageTransferredBlocksStatus(), blocks);
   for (int index = 0; index < blocks; ++index) {
    reader.checkCancelled();
    String status = target.getImageTransferredBlocksStatus();
    if (status != null && index < status.length() && status.charAt(index) == '1') { continue; }
    int offset = index * size;
    GXStructure value = new GXStructure();
    value.add(new GXUInt32(index)); value.add(Arrays.copyOfRange(image, offset, offset + Math.min(size, image.length - offset)));
    reader.method(target, 2, value, DataType.STRUCTURE, rights);
    report(options, ImageUpdateStage.TRANSFERRING, ++transferred, blocks, image.length, size);
   }
   reader.read(target, 3, rights);
   if (count(target.getImageTransferredBlocksStatus(), blocks) == blocks) { break; }
   if (pass >= options.getMaxBlockTransferRetries()) { throw new IOException(message("incomplete")); }
  }
  if (options.isVerify()) {
   report(options, ImageUpdateStage.VERIFYING, blocks, blocks, image.length, size);
   reader.withDeadline(options.getVerificationTimeout(), () -> {
    invoke(reader, target, 3, rights);
    awaitStatus(reader, target, options, rights, ImageTransferStatus.IMAGE_VERIFICATION_SUCCESSFUL, options.getVerificationTimeout(), false);
    return null;
   });
  }
  if (options.isActivate()) {
   reader.read(target, 6, rights);
   if (target.getImageTransferStatus() != ImageTransferStatus.IMAGE_VERIFICATION_SUCCESSFUL) { throw new IllegalStateException(message("verificationRequired")); }
   reader.read(target, 7, rights);
   if (!matches(target, identifier, image.length)) { throw new IllegalStateException(message("mismatch")); }
   report(options, ImageUpdateStage.ACTIVATING, blocks, blocks, image.length, size);
   reader.withDeadline(options.getActivationTimeout(), () -> {
    try { invoke(reader, target, 4, rights); }
    catch (Exception error) {
     if (!options.isReconnectAfterActivation() || !connectionFailure(error)) { throw error; }
     reader.invalidateConnection();
    }
    awaitStatus(reader, target, options, rights, ImageTransferStatus.IMAGE_ACTIVATION_SUCCESSFUL, options.getActivationTimeout(), options.isReconnectAfterActivation());
    return null;
   });
  }
  report(options, ImageUpdateStage.COMPLETED, blocks, blocks, image.length, size);
 }
 /** Invokes one phase action, accepting the protocol temporary-failure response as an asynchronous start.
  * @param reader session reader
  * @param target image object
  * @param action verification or activation method index
  * @param rights permission override
  * @throws Exception if the action fails for another reason
  */
 private static void invoke(GXDLMSReader reader, GXDLMSImageTransfer target, int action, Boolean rights) throws Exception {
  try { reader.method(target, action, c -> action == 3 ? target.imageVerify(c) : target.imageActivate(c), rights); }
  catch (GXDLMSException error) { if (error.getErrorCode() != ErrorCode.TEMPORARY_FAILURE.getValue()) { throw error; } }
 }
 /** Polls a phase status under the enclosing reader deadline, without repeating a phase action.
  * @param reader session reader
  * @param target image object
  * @param options polling settings
  * @param rights permission override
  * @param expected successful status
  * @param timeout maximum polling time
  * @param reconnect whether connection failures permit a fresh association
  * @throws Exception on timeout, cancellation, terminal status or communication failure
  */
 private static void awaitStatus(GXDLMSReader reader, GXDLMSImageTransfer target, GXImageUpdateOptions options,
  Boolean rights, ImageTransferStatus expected, Duration timeout, boolean reconnect) throws Exception {
  long started = System.nanoTime();
  while (true) {
   reader.checkCancelled();
   Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
   if (elapsed.compareTo(timeout) >= 0) { throw new TimeoutException(message("timeout", expected)); }
   try {
    if (!reader.isConnected()) {
     if (!reconnect) { throw new IOException(message("disconnected")); }
     reader.initializeConnection(null);
    }
    reader.read(target, 6, rights);
    ImageTransferStatus actual = target.getImageTransferStatus();
    if (actual == expected) { return; }
    if (actual == ImageTransferStatus.IMAGE_VERIFICATION_FAILED || actual == ImageTransferStatus.IMAGE_ACTIVATION_FAILED) {
     throw new IllegalStateException(message("failed", actual));
    }
   } catch (Exception error) {
    if (!reconnect || !connectionFailure(error)) { throw error; }
    reader.invalidateConnection();
   }
   Duration remaining = timeout.minus(Duration.ofNanos(System.nanoTime() - started));
   if (remaining.isNegative() || remaining.isZero()) { throw new TimeoutException(message("timeout", expected)); }
   long wait = Math.min(Integer.MAX_VALUE, Math.max(1, (long) Math.ceil(options.getPollInterval().toNanos() / 1000000.0)));
   if (remaining.compareTo(Duration.ofMillis(wait)) < 0) { wait = Math.max(1, remaining.toMillis()); }
   reader.delay((int) wait);
  }
 }
 /** Classifies failures that can follow an activation reboot.
  * @param error encountered failure
  * @return whether reconnecting is permitted
  */
 private static boolean connectionFailure(Exception error) {
  return error instanceof IOException || error instanceof TimeoutException
   || error instanceof GXDLMSException && ((GXDLMSException) error).getErrorCode() == ErrorCode.DISCONNECT_MODE.getValue();
 }
 /** Counts confirmed blocks within the expected image range.
  * @param bitmap received-block bitmap, or null
  * @param blocks expected block count
  * @return confirmed block count
  */
 private static int count(String bitmap, int blocks) {
  int result = 0;
  for (int index = 0; index < blocks; ++index) {
   if (bitmap != null && index < bitmap.length() && bitmap.charAt(index) == '1') { ++result; }
  }
  return result;
 }
 /** Matches activation metadata exactly, preventing accidental resume or activation of another image.
  * @param target image object
  * @param identifier expected identifier
  * @param length expected image size
  * @return whether a matching activation candidate exists
  */
 private static boolean matches(GXDLMSImageTransfer target, byte[] identifier, int length) {
  if (target.getImageActivateInfo() != null) {
   for (GXDLMSImageActivateInfo info : target.getImageActivateInfo()) {
    if (info != null && info.getSize() == length && Arrays.equals(info.getIdentification(), identifier)) { return true; }
   }
  }
  return false;
 }
 /** Reports bounded progress, isolating host observer exceptions.
  * @param options observer settings
  * @param stage current phase
  * @param transferred blocks sent or confirmed
  * @param blocks total blocks
  * @param length total image bytes
  * @param size full block bytes
  */
 private static void report(GXImageUpdateOptions options, ImageUpdateStage stage, int transferred, int blocks, long length, int size) {
  if (options.getOnProgress() != null) {
   try { options.getOnProgress().accept(new GXImageUpdateProgress(stage, transferred, blocks, Math.min(length, (long) transferred * size))); }
   catch (RuntimeException ignored) { /* Host reporting cannot interrupt firmware updates. */ }
  }
 }
}
