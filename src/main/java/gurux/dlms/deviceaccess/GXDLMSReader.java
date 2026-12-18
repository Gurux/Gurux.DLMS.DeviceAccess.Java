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

import gurux.common.IGXAsyncMedia;
import gurux.common.ReceiveParameters;
import gurux.common.enums.TraceLevel;
import gurux.dlms.*;
import gurux.dlms.enums.*;
import gurux.dlms.objects.*;
import gurux.dlms.secure.GXDLMSSecureClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Transport-independent DLMS/COSEM access with serialized complete workflows.
 * Synchronous methods block and must not run on UI threads. Async methods use a
 * dedicated session worker to await native media futures. Canceling active work
 * closes its transport; canceling queued work does not affect another operation.
 * The caller owns the client and media. {@link #closeConnection()} is reusable;
 * {@link #close()} is terminal. Callbacks run inline and must not reenter the reader.
 *
 * <p>Unless documented otherwise, asynchronous operations complete exceptionally
 * with {@link IllegalStateException} after disposal or when an association is
 * required but disconnected, {@link SecurityException} for local access denial,
 * {@link GXDLMSException} for a meter rejection, and {@link IOException} or
 * {@link TimeoutException} for transport failures or expired I/O deadlines.
 * Cancel the original returned future to abort its active I/O; cancellation of
 * a derived continuation does not automatically cancel the original operation.
 * A future returning {@link Void} completes normally with {@code null}.
 * Request builders and host notification/initialization callbacks propagate
 * their failures through the owning operation's future.</p>
 */
public class GXDLMSReader implements AutoCloseable {
    /** Client and mutable protocol counters owned by this reader's session. */
    private final GXDLMSSecureClient client;
    /** Caller-owned asynchronous media. */
    private final IGXAsyncMedia media;
    /** Immutable-by-ownership option snapshot. */
    private final GXDLMSReaderOptions options;
    /** Serial operation scheduler and cancellation owner. */
    private final GXSession session;
    /** Reconnection configuration snapshot. */
    private GXDLMSConnectOptions connectOptions = new GXDLMSConnectOptions();
    /** Current setup packet timeout; otherwise constructor timeout. */
    private int waitTime;
    /** Current setup rejection attempts; otherwise constructor attempts. */
    private int retryCount;
    /** Minimum spacing between transmitted requests in milliseconds. */
    private volatile int frameDelay;
    /** Last transmission monotonic time. */
    private long lastSend;
    /** True after the association handshake. */
    private volatile boolean connected;
    /** Association discovery is independent of manually supplied object count. */
    private volatile boolean associationViewLoaded;
    /** Whether operations perform local permissions checks. */
    private volatile boolean checkAccessRights;
    /** Terminal state after disposal. */
    private volatile boolean disposed;
    /** Shared terminal cleanup, published before scheduling so concurrent disposal is idempotent. */
    private final java.util.concurrent.atomic.AtomicReference<CompletableFuture<Void>> disposal =
            new java.util.concurrent.atomic.AtomicReference<>();
    /** Current workflow deadline, scoped on the session worker. */
    private final ThreadLocal<Long> deadline = ThreadLocal.withInitial(() -> Long.MAX_VALUE);
    /** Prevents reentrant session calls from host callbacks on the worker. */
    private final ThreadLocal<Boolean> inCallback = ThreadLocal.withInitial(() -> false);
    /** Text observer; failures are isolated. */
    private volatile Consumer<String> onTrace;
    /** Immutable packet observer; failures are isolated. */
    private volatile Consumer<GXPacketTrace> onPacketTrace;
    /** Structured notification callback; failures propagate. */
    private volatile Consumer<GXReplyData> onNotificationReceived;
    /** XML notification callback; failures propagate. */
    private volatile Consumer<Object> onNotification;
    /** Optical transport callback awaited by connection initialization. */
    private volatile GXModeEHandler onModeE;
    /** Optional host key chooser; the reader never subscribes to client key events. */
    private volatile java.util.function.Function<GXCryptoKeyParameter, Path> onKeyPathRequested;

    /** Creates a reader using default settings.
     * @param client caller-owned client
     * @param media caller-owned asynchronous media
     * @throws NullPointerException if the client or media is null */
    public GXDLMSReader(GXDLMSSecureClient client, IGXAsyncMedia media) {
        this(client, media, new GXDLMSReaderOptions());
    }

    /** Creates one independent reader and snapshots its options.
     * @param client caller-owned secure DLMS client
     * @param media caller-owned asynchronous transport
     * @param options constructor settings, copied before use
     * @throws IllegalArgumentException for invalid settings
     * @throws NullPointerException for missing required arguments */
    public GXDLMSReader(GXDLMSSecureClient client, IGXAsyncMedia media, GXDLMSReaderOptions options) {
        this.client = Objects.requireNonNull(client);
        this.media = Objects.requireNonNull(media);
        this.options = new GXDLMSReaderOptions(Objects.requireNonNull(options));
        this.options.validate();
        waitTime = this.options.getWaitTime();
        retryCount = this.options.getRetryCount();
        frameDelay = this.options.getFrameDelay();
        checkAccessRights = this.options.isCheckAccessRights();
        associationViewLoaded = this.options.isAssociationViewLoaded();
        session = new GXSession(media);
    }

    /** Returns the caller-owned client; modify it only while the reader is idle.
     * @return session client */
    public GXDLMSSecureClient getClient() { return client; }
    /** Returns the caller-owned media.
     * @return asynchronous transport */
    public IGXAsyncMedia getMedia() { return media; }
    /** Reports whether both association and transport are open.
     * @return connected state */
    public boolean isConnected() { return !disposed && connected && media.isOpen(); }
    /** Reports whether discovery completed or a discovered view was supplied.
     * @return discovery state */
    public boolean isAssociationViewLoaded() { return associationViewLoaded; }
    /** Returns the local permission policy.
     * @return true to enforce local rights */
    public boolean isCheckAccessRights() { return checkAccessRights; }
    /** Changes local permission checking; the meter always enforces its own policy.
     * @param value local policy */
    public void setCheckAccessRights(boolean value) { checkAccessRights = value; }
    /** Returns the minimum spacing between requests.
     * @return milliseconds */
    public int getFrameDelay() { return frameDelay; }
    /** Changes request pacing.
     * @param value nonnegative milliseconds
     * @throws IllegalArgumentException for negative delays */
    public void setFrameDelay(int value) {
        if (value < 0) { throw new IllegalArgumentException(Messages.get("InvalidOptions")); }
        frameDelay = value;
    }
    /** Sets the text observer, enabled by the configured trace level.
     * @param value observer, or null */
    public void setOnTrace(Consumer<String> value) { onTrace = value; }
    /** Sets the packet observer, independent of text trace level.
     * @param value observer, or null */
    public void setOnPacketTrace(Consumer<GXPacketTrace> value) { onPacketTrace = value; }
    /** Sets the structured notification handler. Consume reply data before returning.
     * @param value handler, or null */
    public void setOnNotificationReceived(Consumer<GXReplyData> value) { onNotificationReceived = value; }
    /** Sets the notification XML handler.
     * @param value handler, or null */
    public void setOnNotification(Consumer<Object> value) { onNotification = value; }
    /** Sets host-controlled optical transport configuration.
     * @param value awaited optical callback, or null */
    public void setOnModeE(GXModeEHandler value) { onModeE = value; }
    /** Sets a host key-file chooser; applications invoke it from their client key event.
     * @param value chooser called for each request, or null */
    public void setOnKeyPathRequested(java.util.function.Function<GXCryptoKeyParameter, Path> value) { onKeyPathRequested = value; }
    /** Returns the current host key chooser without caching any selected file.
     * @return chooser, or null */
    public java.util.function.Function<GXCryptoKeyParameter, Path> getOnKeyPathRequested() { return onKeyPathRequested; }
    /** Invokes the host key chooser, propagating host/file errors and retaining no path.
     * @param parameter requested key identity
     * @return selected path, or null to cancel selection
     * @throws RuntimeException if the host key chooser fails */
    public Path requestKeyPath(GXCryptoKeyParameter parameter) {
        var callback = onKeyPathRequested;
        if (callback == null) { return null; }
        boolean previous = inCallback.get(); inCallback.set(true);
        try { return callback.apply(parameter); }
        finally { inCallback.set(previous); }
    }
    /** Returns a defensive copy of settings for focused workflow helpers.
     * @return option snapshot */
    GXDLMSReaderOptions getReaderOptions() { return new GXDLMSReaderOptions(options); }

    /** Executes one session workflow, rejecting host-callback reentry.
     * @param <T> result type
     * @param action complete workflow
     * @param requireConnection whether a connected association is required
     * @return cancellable operation result */
    private <T> CompletableFuture<T> execute(GXCheckedSupplier<T> action, boolean requireConnection) {
        if (inCallback.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException(Messages.get("CallbackReentry")));
        }
        return session.submit(() -> {
            if (disposed) { throw new IllegalStateException(Messages.get("Disposed")); }
            checkCancelled();
            if (requireConnection && !isConnected()) {
                throw new IllegalStateException(Messages.get("NotConnected"));
            }
            return action.get();
        });
    }

    /** Waits for a public reader future while preserving its original checked cause.
     * @param <T> result type
     * @param future public result
     * @return completed result
     * @throws Exception for operation failure or interruption */
    private static <T> T blocking(CompletableFuture<T> future) throws Exception {
        try { return future.get(); }
        catch (ExecutionException ex) {
            if (ex.getCause() instanceof Exception cause) { throw cause; }
            throw new CompletionException(ex.getCause());
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw ex;
        }
    }
    /** Checks cancellation and the current whole-workflow deadline.
     * @throws CancellationException when canceled */
    void checkCancelled() {
        session.check();
    }
    /** Returns remaining positive I/O timeout within any phase deadline.
     * @return remaining milliseconds
     * @throws TimeoutException if the deadline expired */
    private int remainingWait() throws TimeoutException {
        long end = deadline.get();
        if (end == Long.MAX_VALUE) { return waitTime; }
        long left = end - System.nanoTime();
        if (left <= 0) { throw new TimeoutException(Messages.get("Timeout")); }
        return (int) Math.min(waitTime, Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
    }
    /** Awaits a native future, applying the phase deadline and cancellation.
     * @param <T> result type
     * @param future native asynchronous action
     * @return completed native result
     * @throws Exception for failure, deadline or cancellation */
    <T> T await(CompletableFuture<T> future) throws Exception {
        remainingWait();
        long end = deadline.get();
        long timeout = end == Long.MAX_VALUE ? Long.MAX_VALUE
                : Math.max(1, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
        checkCancelled();
        return session.await(future, timeout);
    }
    /** Runs a nested phase under the earlier of its own and its caller's deadline.
     * @param <T> result type
     * @param timeout positive total phase deadline
     * @param action phase action
     * @return phase result
     * @throws Exception for phase failure or expiry */
    <T> T withDeadline(Duration timeout, GXCheckedSupplier<T> action) throws Exception {
        long previous = deadline.get();
        if (timeout.isZero() || timeout.isNegative()) { throw new IllegalArgumentException(Messages.get("InvalidOptions")); }
        long duration = timeout.toNanos();
        deadline.set(Math.min(previous, Math.addExact(System.nanoTime(), duration)));
        try {
            checkCancelled(); remainingWait();
            T result = action.get(); remainingWait(); return result;
        }
        finally { deadline.set(previous); }
    }
    /** Sleeps cooperatively without holding any monitor.
     * @param milliseconds nonnegative delay
     * @throws Exception for cancellation, deadline or interruption */
    void delay(int milliseconds) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds);
        do {
            checkCancelled();
            remainingWait();
            long left = end - System.nanoTime();
            if (left <= 0) { return; }
            TimeUnit.NANOSECONDS.sleep(Math.min(left, TimeUnit.MILLISECONDS.toNanos(25)));
        } while (true);
    }
    /** Reports text without letting a logging subscriber break meter communication.
     * @param text complete diagnostic */
    void trace(String text) {
        if (options.getTraceLevel() != TraceLevel.OFF) { observe(onTrace, text); }
    }
    /** Calls an observer while isolating ordinary subscriber failures.
     * @param <T> observation type
     * @param observer optional observer
     * @param value observation */
    private <T> void observe(Consumer<T> observer, T value) {
        if (observer == null) { return; }
        boolean previous = inCallback.get();
        inCallback.set(true);
        try { observer.accept(value); }
        catch (Exception ignored) { /* diagnostic callbacks cannot fail meter operations */ }
        finally { inCallback.set(previous); }
    }
    /** Closes invalidated I/O before another operation may reuse its receive buffer.
     * @throws Exception for shutdown failure */
    void invalidateConnection() throws Exception {
        connected = false;
        associationViewLoaded = false;
        // Cleanup deliberately ignores the canceled operation's token.
        try { media.closeAsync().get(); }
        catch (ExecutionException ex) {
            if (ex.getCause() instanceof Exception cause) { throw cause; }
            throw ex;
        }
    }

    /** Exchanges a complete packet under buffered receive mode.
     * @param data request or null for streaming continuation
     * @param reply reply accumulator
     * @throws Exception for framing, meter, transport, deadline or cancellation failure */
    private void packet(byte[] data, GXReplyData reply) throws Exception {
        if (data == null && !reply.isStreaming()) { return; }
        try (IGXAsyncMedia.SynchronousScope scope = media.beginSynchronous()) {
            for (int attempt = 0; ; ++attempt) {
                checkCancelled();
                if (!media.isOpen()) { throw new IOException(Messages.get("Closed")); }
                if (data != null && data.length != 0) {
                    if (lastSend != 0 && frameDelay > 0) {
                        delay((int) Math.max(0, frameDelay - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastSend)));
                    }
                    trace("TX: " + GXDLMSTranslator.toHex(data));
                    observe(onPacketTrace, new GXPacketTrace(true, data));
                    session.await(media.sendAsync(data, null), remainingWait());
                    lastSend = System.nanoTime();
                }
                long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remainingWait());
                GXByteBuffer buffer = new GXByteBuffer();
                GXByteBuffer captured = new GXByteBuffer();
                GXReplyData notify = new GXReplyData();
                boolean hdlc = client.getInterfaceType() == InterfaceType.HDLC
                        || client.getInterfaceType() == InterfaceType.HDLC_WITH_MODE_E
                        || client.getInterfaceType() == InterfaceType.PLC_HDLC;
                ReceiveParameters<byte[]> parameters = new ReceiveParameters<>(byte[].class);
                parameters.setEop(hdlc ? (byte) 0x7E : null);
                parameters.setAllData(false);
                parameters.setCount(Math.max(1, client.getFrameSize(buffer)));
                reply.setError((short) 0);
                while (true) {
                    checkCancelled();
                    int left = (int) Math.min(remainingWait(), TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
                    if (left <= 0) { throw new TimeoutException(Messages.get("Timeout")); }
                    parameters.setWaitTime(left);
                    parameters.setReply(null);
                    if (!session.await(media.receiveAsync(parameters), left)) {
                        throw new TimeoutException(Messages.get("Timeout"));
                    }
                    byte[] chunk = parameters.getReply();
                    if (chunk == null || chunk.length == 0) { continue; }
                    buffer.set(chunk);
                    captured.set(chunk);
                    if (captured.size() > 16 * 1024 * 1024) { throw new IOException(Messages.get("FrameSize")); }
                    boolean complete;
                    do {
                        checkCancelled();
                        if (System.nanoTime() >= end) { throw new TimeoutException(Messages.get("Timeout")); }
                        int previousPosition = buffer.position();
                        complete = client.getData(buffer, reply, notify);
                        if (notify.isNotify() && notify.isComplete() && !notify.isMoreData()) {
                            if (notify.getCommand() == Command.DATA_NOTIFICATION
                                    && (notify.getInvokeId() & 0x40000000L) != 0) {
                                for (byte[] frame : client.dataNotificationConfirm(notify)) {
                                    trace("TX: " + GXDLMSTranslator.toHex(frame));
                                    observe(onPacketTrace, new GXPacketTrace(true, frame));
                                    session.await(media.sendAsync(frame, null), remainingWait());
                                    lastSend = System.nanoTime();
                                }
                            }
                        boolean previous = inCallback.get();
                        inCallback.set(true);
                        try {
                            if (onNotificationReceived != null) { onNotificationReceived.accept(notify); }
                            if (onNotification != null) {
                                onNotification.accept(new GXDLMSTranslator(TranslatorOutputType.SIMPLE_XML)
                                        .dataToXml(notify.getData()));
                            }
                        } finally { inCallback.set(previous); }
                            notify.clear();
                            if (reply.getCommand() == Command.NONE
                                    && reply.getData().size() == 0 && !reply.isMoreData()) {
                                // Gurux moves an in-band notification out of reply but retains its read cursor.
                                reply.clear();
                            }
                            boolean consumed = buffer.position() > previousPosition;
                            buffer.trim();
                            if (!complete && consumed && buffer.available() != 0) { continue; }
                        }
                        break;
                    } while (true);
                    if (complete) { break; }
                    if (!hdlc) { parameters.setCount(Math.max(1, client.getFrameSize(buffer))); }
                }
                trace("RX: " + captured);
                observe(onPacketTrace, new GXPacketTrace(false, captured.array()));
                if (reply.getError() == ErrorCode.REJECTED.getValue() && attempt + 1 < retryCount) {
                    reply.clear(); delay(100); continue;
                }
                if (reply.getError() != 0) { throw new GXDLMSException(reply.getError()); }
                return;
            }
        } catch (GXDLMSException ex) { throw ex; }
        catch (Exception ex) {
            try { invalidateConnection(); } catch (Exception cleanup) { ex.addSuppressed(cleanup); }
            throw ex;
        }
    }
    /** Follows all block and streaming continuations for one request.
     * @param data request bytes
     * @param reply accumulating response
     * @throws Exception for packet or block failure */
    private void dataBlock(byte[] data, GXReplyData reply) throws Exception {
        try (IGXAsyncMedia.SynchronousScope scope = media.beginSynchronous()) {
            packet(data, reply);
            while (reply.isMoreData()) {
                packet(reply.isStreaming() ? null : client.receiverReady(reply), reply);
            }
        }
    }
    /** Exchanges frames in sequence under the current complete operation.
     * @param frames ordered requests, or null
     * @return last accumulated response
     * @throws Exception for protocol or transport failure */
    private GXReplyData exchangeCore(byte[][] frames) throws Exception {
        GXReplyData reply = new GXReplyData();
        if (frames != null) {
            for (byte[] frame : frames) { reply.clear(); dataBlock(frame, reply); }
        }
        return reply;
    }
    /** Exchanges caller-generated protocol requests without local access checks.
     * @param factory request builder executed inside the session
     * @return final response
     * @throws Exception for request or exchange failure */
    public GXReplyData exchange(GXRequestFactory factory) throws Exception { return blocking(exchangeAsync(factory)); }
    /** Exchanges caller-generated requests asynchronously; caller owns access checks.
     * @param factory request builder executed inside the session
     * @return cancellable future completing with the final response */
    public CompletableFuture<GXReplyData> exchangeAsync(GXRequestFactory factory) {
        return execute(() -> exchangeCore(factory.create(client)), true);
    }
    /** Exchanges one raw packet without requiring association state.
     * Retains the original asynchronous extension hook so existing subclasses
     * overriding {@link #readDLMSPacketAsync(byte[], GXReplyData)} still intercept synchronous calls.
     * @param data request bytes
     * @param reply response accumulator
     * @throws Exception for exchange failure */
    public void readDlmsPacket(byte[] data, GXReplyData reply) throws Exception { blocking(readDLMSPacketAsync(data, reply)); }
    /** Exchanges one raw packet asynchronously.
     * @param data request bytes
     * @param reply response accumulator
     * @return a cancellable future completing with {@code null} after the packet exchange;
     *         protocol, transport and timeout failures complete it exceptionally */
    public CompletableFuture<Void> readDlmsPacketAsync(byte[] data, GXReplyData reply) {
        return execute(() -> { packet(data, reply); return null; }, false);
    }
    /** Exchanges one raw packet using the legacy method name; blocks until completion.
     * @param data request bytes, or null for a streaming continuation
     * @param reply response accumulator
     * @throws Exception for the same transport, protocol, timeout or cancellation failure as the replacement
     * @deprecated Use {@link #readDlmsPacket(byte[], GXReplyData)} instead. */
    @Deprecated
    public void readDLMSPacket(byte[] data, GXReplyData reply) throws Exception { readDlmsPacket(data, reply); }
    /** Exchanges one raw packet asynchronously using the legacy method name.
     * @param data request bytes, or null for a streaming continuation
     * @param reply response accumulator
     * @return the replacement's cancellable future, completing with {@code null} after the packet exchange;
     *         transport, protocol and timeout failures complete it exceptionally
     * @deprecated Use {@link #readDlmsPacketAsync(byte[], GXReplyData)} instead. */
    @Deprecated
    public CompletableFuture<Void> readDLMSPacketAsync(byte[] data, GXReplyData reply) {
        return readDlmsPacketAsync(data, reply);
    }
    /** Exchanges ordered raw requests and follows blocks without checking association state.
     * @param frames ordered requests
     * @param reply final response accumulator
     * @return true after a successful exchange
     * @throws Exception for exchange failure */
    public boolean readDataBlock(byte[][] frames, GXReplyData reply) throws Exception {
        return blocking(readDataBlockAsync(frames, reply));
    }
    /** Exchanges raw frames asynchronously.
     * @param frames ordered requests
     * @param reply final response accumulator
     * @return cancellable future completing with true */
    public CompletableFuture<Boolean> readDataBlockAsync(byte[][] frames, GXReplyData reply) {
        return execute(() -> {
            if (frames != null) { for (byte[] frame : frames) { reply.clear(); dataBlock(frame, reply); } }
            return true;
        }, false);
    }
    /** Exchanges one request and follows all response blocks.
     * @param data initial request
     * @param reply response accumulator
     * @throws Exception for exchange failure */
    public void readDataBlock(byte[] data, GXReplyData reply) throws Exception { blocking(readDataBlockAsync(data, reply)); }
    /** Exchanges one request and follows all blocks asynchronously.
     * @param data initial request
     * @param reply response accumulator
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> readDataBlockAsync(byte[] data, GXReplyData reply) {
        return execute(() -> { dataBlock(data, reply); return null; }, false);
    }

    /** Opens and authenticates using previous connection settings.
     * @throws Exception for setup failure */
    public void connect() throws Exception { connect(null); }
    /** Opens, authenticates and optionally discovers objects.
     * @param settings setup options, or null to reuse the last snapshot
     * @throws Exception for setup or discovery failure */
    public void connect(GXDLMSConnectOptions settings) throws Exception { blocking(connectAsync(settings)); }
    /** Opens and authenticates asynchronously using saved settings.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> connectAsync() { return connectAsync(null); }
    /** Opens, authenticates and optionally discovers objects asynchronously.
     * @param settings copied options, or null for saved settings
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> connectAsync(GXDLMSConnectOptions settings) {
        return execute(() -> { connectCore(settings, settings == null || settings.isReadAssociationView()); return null; }, false);
    }
    /** Performs setup without association discovery.
     * @param settings copied options, or null for saved settings
     * @throws Exception for setup failure */
    public void initializeConnection(GXDLMSConnectOptions settings) throws Exception { blocking(initializeConnectionAsync(settings)); }
    /** Performs setup without discovery asynchronously.
     * @param settings copied options, or null for saved settings
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> initializeConnectionAsync(GXDLMSConnectOptions settings) {
        return execute(() -> { connectCore(settings, false); return null; }, false);
    }
    /** Performs the connection handshake and restores operation timeouts before discovery.
     * @param settings optional settings snapshot
     * @param discover whether discovery is requested
     * @throws Exception for setup or discovery failure */
    private void connectCore(GXDLMSConnectOptions settings, boolean discover) throws Exception {
        if (settings != null) {
            GXDLMSConnectOptions snapshot = new GXDLMSConnectOptions(settings); snapshot.validate(); connectOptions = snapshot;
        }
        if (!isConnected()) {
            waitTime = connectOptions.getWaitTime(); retryCount = connectOptions.getRetryCount();
            try {
                updateInvocationCounter();
                prepareMedia();
                handshake();
                connected = true;
            } catch (Exception ex) {
                try { invalidateConnection(); } catch (Exception cleanup) { ex.addSuppressed(cleanup); }
                throw ex;
            } finally { waitTime = options.getWaitTime(); retryCount = options.getRetryCount(); }
        }
        if (discover) { association(false); }
    }
    /** Prepares the transport without negotiating a DLMS association.
     * @throws Exception if initialization fails */
    public void prepareTransport() throws Exception { blocking(prepareTransportAsync()); }

    /** Opens and initializes closed media once, including configured Mode E negotiation.
     * @return completion of transport preparation */
    public CompletableFuture<Void> prepareTransportAsync() {
        return execute(() -> {
            if (!media.isOpen()) {
                try { prepareMedia(); }
                catch (Exception ex) {
                    try { invalidateConnection(); } catch (Exception cleanup) { ex.addSuppressed(cleanup); }
                    throw ex;
                }
            }
            return null;
        }, false);
    }

    /** Runs a caller-framed exchange without DLMS parsing or retries.
     * The callback owns receive deadlines and buffering. Do not retain the media
     * or call reader methods from the callback. Use a separate reader for typed operations.
     * @param <T> result type
     * @param exchange asynchronous transport operation
     * @return callback result, possibly null for expected silence */
    public <T> CompletableFuture<T> executeRawTransportAsync(
            java.util.function.BiFunction<IGXAsyncMedia, GXCancellationToken, CompletionStage<T>> exchange) {
        Objects.requireNonNull(exchange);
        return execute(() -> {
            try {
                if (!media.isOpen()) { session.await(media.openAsync(), remainingWait()); }
                checkCancelled();
                inCallback.set(true);
                try {
                    return session.await(exchange.apply(media, session.token()).toCompletableFuture(), Long.MAX_VALUE);
                } finally { inCallback.set(false); }
            } catch (Exception ex) {
                try { invalidateConnection(); } catch (Exception cleanup) { ex.addSuppressed(cleanup); }
                throw ex;
            }
        }, false);
    }

    /** Opens host media and awaits either custom or built-in optical initialization.
     * @throws Exception for open or initialization failure */
    private void prepareMedia() throws Exception {
        boolean custom = options.getInitializeMedia() != null || options.getInitializeMediaAsync() != null;
        if (!media.isOpen()) {
            if (!custom && client.getInterfaceType() == InterfaceType.HDLC_WITH_MODE_E) {
                modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.INIT_MODE_E, 300);
            }
            session.await(media.openAsync(), remainingWait());
        }
        if (custom) {
            boolean previous = inCallback.get(); inCallback.set(true);
            try {
                if (options.getInitializeMedia() != null) { options.getInitializeMedia().accept(this::checkCancelled); }
                else { session.await(options.getInitializeMediaAsync().initialize(this::checkCancelled).toCompletableFuture(), remainingWait()); }
            } finally { inCallback.set(previous); }
            checkCancelled();
        } else if (client.getInterfaceType() == InterfaceType.HDLC_WITH_MODE_E) { optical(); }
    }
    /** Executes host optical configuration with cancellation and bounded waiting.
     * @param operation optical operation
     * @param speed negotiated speed or zero
     * @throws Exception for host callback failure */
    private void modeE(gurux.dlms.deviceaccess.enums.ModeEOperation operation, int speed) throws Exception {
        if (onModeE == null) { throw new IllegalStateException(Messages.get("ModeECallback")); }
        boolean previous = inCallback.get(); inCallback.set(true);
        try { session.await(onModeE.apply(media, operation, speed, this::checkCancelled).toCompletableFuture(), remainingWait()); }
        finally { inCallback.set(previous); }
    }
    /** Negotiates IEC 62056-21 identification and the HDLC baud-rate switch.
     * @throws Exception for invalid reply or transport failure */
    private void optical() throws Exception {
        try (IGXAsyncMedia.SynchronousScope scope = media.beginSynchronous()) {
            delay(connectOptions.getOpticalHeadInitialDelay());
            byte[] query = "/?!\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            session.await(media.sendAsync(query), remainingWait());
            ReceiveParameters<byte[]> p = new ReceiveParameters<>(byte[].class);
            p.setCount(1); p.setEop((byte) '\n'); p.setWaitTime(remainingWait());
            if (!opticalReceive(p, remainingWait())) {
                recoverOpticalLink();
                p.setReply(null);
                session.await(media.sendAsync(query), remainingWait());
                if (!opticalReceive(p, remainingWait())) {
                    throw new TimeoutException(Messages.get("Timeout"));
                }
            }
            if (Arrays.equals(query, p.getReply())) {
                p.setReply(null);
                if (!opticalReceive(p, remainingWait())) {
                    recoverOpticalLink();
                    modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.RECOVER_MODE_E, 9600);
                    modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.DISCONNECT_MODE_E, 0);
                    throw new TimeoutException(Messages.get("Timeout"));
                }
            }
            byte[] id = p.getReply();
            int offset = 0;
            while (id != null && offset < id.length && id[offset] != '/') { ++offset; }
            if (id == null || id.length - offset < 5 || id[offset] != '/') {
                p.setReply(null); p.setWaitTime(connectOptions.getOpticalHeadInvalidResponseWaitTime());
                opticalReceive(p, connectOptions.getOpticalHeadInvalidResponseWaitTime());
                modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.DISCONNECT_MODE_E, 0);
                throw new IOException(Messages.get("OpticalReply"));
            }
            byte baudCode = id[offset + 4];
            if (baudCode < '0' || baudCode > '9') { throw new IOException(Messages.get("OpticalReply")); }
            int[] speeds = {300, 600, 1200, 2400, 4800, 9600, 19200, 38400, 57600, 115200};
            int speed = speeds[baudCode - '0'];
            byte[] ack = new byte[] {6, '2', baudCode, '2', '\r', '\n'};
            session.await(media.sendAsync(ack), remainingWait());
            delay(connectOptions.getOpticalHeadSwitchDelay());
            p.setReply(null); p.setCount(1); p.setWaitTime(connectOptions.getOpticalHeadEchoWaitTime());
            opticalReceive(p, connectOptions.getOpticalHeadEchoWaitTime());
            modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.SWITCH_MODE_E, speed);
            delay(connectOptions.getOpticalHeadReadyDelay());
        }
    }
    /** Treats a native receive timeout and a false receive result identically during optical negotiation.
     * @param parameters bounded receive conditions
     * @param timeout positive outer timeout in milliseconds
     * @return true after a complete optical reply, false on timeout
     * @throws Exception for cancellation or non-timeout transport failure */
    private boolean opticalReceive(ReceiveParameters<byte[]> parameters, int timeout) throws Exception {
        try { return session.await(media.receiveAsync(parameters), Math.min(timeout, remainingWait())); }
        catch (TimeoutException ex) { checkCancelled(); return false; }
    }
    /** Leaves a previously active binary link and restores optical framing if failed DISC closed media.
     * @throws Exception for host recovery, reopening or cancellation failure */
    private void recoverOpticalLink() throws Exception {
        try { disconnectCore(); } catch (Exception ignored) { checkCancelled(); }
        if (!media.isOpen()) {
            modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.INIT_MODE_E, 300);
            session.await(media.openAsync(), remainingWait());
        }
        modeE(gurux.dlms.deviceaccess.enums.ModeEOperation.DISCONNECT_MODE_E, 0);
    }
    /** Sends SNRM when required and authenticates unless the association is pre-established.
     * @throws Exception for negotiation or authentication failure */
    private void handshake() throws Exception {
        if (!client.isPreEstablishedConnection() || !connectOptions.isIgnoreSnrmWithPreEstablished()) { snrmCore(); }
        if (!client.isPreEstablishedConnection()) { aarqCore(); }
    }
    /** Negotiates HDLC link parameters when this interface requires SNRM.
     * @throws Exception for rejected link setup */
    private void snrmCore() throws Exception {
        byte[] request = client.snrmRequest();
        if (request != null && request.length != 0) {
            GXReplyData reply = new GXReplyData(); dataBlock(request, reply); client.parseUAResponse(reply.getData());
        }
    }
    /** Performs HDLC link negotiation on an already prepared transport.
     * @throws Exception for link negotiation failure */
    public void snrmRequest() throws Exception { blocking(snrmRequestAsync()); }
    /** Performs HDLC link negotiation asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> snrmRequestAsync() {
        return execute(() -> { snrmCore(); return null; }, false);
    }
    /** Performs AARQ and HLS authentication on an already prepared link.
     * @throws Exception for association failure */
    public void aarqRequest() throws Exception { blocking(aarqRequestAsync()); }
    /** Authenticates asynchronously on an already prepared link.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> aarqRequestAsync() {
        return execute(() -> { aarqCore(); return null; }, false);
    }
    /** Authenticates the application association, including HLS.
     * @throws Exception for rejected association or challenge */
    private void aarqCore() throws Exception {
        GXReplyData reply = exchangeCore(client.aarqRequest());
        client.parseAareResponse(reply.getData());
        if (client.getAuthentication().getValue() > Authentication.LOW.getValue()) {
            reply = exchangeCore(client.getApplicationAssociationRequest());
            client.parseApplicationAssociationResponse(reply.getData());
        }
    }
    /** Reads a public invocation counter and restores the original security configuration.
     * @throws Exception for public setup, invalid counter or I/O failure */
    private void updateInvocationCounter() throws Exception {
        String logicalName = connectOptions.getInvocationCounter();
        if (logicalName == null || logicalName.isBlank() || client.getCiphering().getSecurity() == Security.NONE) { return; }
        int address = client.getClientAddress();
        int server = client.getServerAddress();
        Authentication authentication = client.getAuthentication();
        Security security = client.getCiphering().getSecurity();
        Signing signing = client.getCiphering().getSigning();
        byte[] challenge = client.getCtoSChallenge();
        byte[] title = client.getServerSystemTitle();
        String mediaSettings = media.getSettings();
        try {
            client.setServerSystemTitle(null); client.setClientAddress(16); client.setAuthentication(Authentication.NONE);
            client.getCiphering().setSecurity(Security.NONE); client.getCiphering().setSigning(Signing.NONE);
            prepareMedia(); snrmCore(); aarqCore();
            GXDLMSData counter = new GXDLMSData(logicalName);
            Object value = exchangeCore(client.read(counter, 2)).getValue();
            long number = ((Number) value).longValue();
            if (number < 0 || number >= 0xFFFFFFFFL) { throw new ArithmeticException(Messages.get("CounterOverflow")); }
            client.getCiphering().setInvocationCounter(number + 1);
            disconnectCore();
        } finally {
            client.setClientAddress(address); client.setServerAddress(server); client.setAuthentication(authentication);
            client.getCiphering().setSecurity(security); client.getCiphering().setSigning(signing);
            client.setCtoSChallenge(challenge); client.setServerSystemTitle(title);
            if (client.getInterfaceType() == InterfaceType.HDLC_WITH_MODE_E) {
                invalidateConnection(); media.setSettings(mediaSettings);
            }
        }
    }

    /** Discovers association objects only when missing or explicitly refreshed.
     * @param forceRefresh whether to refresh
     * @return current discovered objects
     * @throws Exception for discovery failure */
    public GXDLMSObjectCollection ensureAssociationView(boolean forceRefresh) throws Exception {
        return blocking(ensureAssociationViewAsync(forceRefresh));
    }
    /** Discovers a missing association view.
     * @return current discovered objects
     * @throws Exception for discovery failure */
    public GXDLMSObjectCollection ensureAssociationView() throws Exception { return ensureAssociationView(false); }
    /** Discovers a missing association view asynchronously.
     * @return cancellable future containing the discovered objects */
    public CompletableFuture<GXDLMSObjectCollection> ensureAssociationViewAsync() { return ensureAssociationViewAsync(false); }
    /** Discovers objects asynchronously.
     * @param forceRefresh whether to refresh
     * @return cancellable future containing current objects */
    public CompletableFuture<GXDLMSObjectCollection> ensureAssociationViewAsync(boolean forceRefresh) {
        return execute(() -> association(forceRefresh), true);
    }
    /** Parses a missing association without treating manual objects as a discovered view.
     * @param force refresh existing discovery
     * @return discovered objects
     * @throws Exception for discovery failure */
    private GXDLMSObjectCollection association(boolean force) throws Exception {
        if (!associationViewLoaded || force) {
            GXReplyData reply = exchangeCore(client.getObjectsRequest());
            client.parseObjects(reply.getData(), true);
            associationViewLoaded = true;
        }
        return client.getObjects();
    }
    /** Loads a caller-selected cache or discovers and saves an association view.
     * @param path optional cache file
     * @param forceRefresh ignore cached view
     * @return true when discovery was performed, false for cache/reused view
     * @throws Exception for XML or protocol failure */
    public boolean getAssociationView(Path path, boolean forceRefresh) throws Exception {
        return blocking(getAssociationViewAsync(path, forceRefresh));
    }
    /** Discovers objects without file caching.
     * @return whether discovery occurred
     * @throws Exception for discovery failure */
    public boolean getAssociationView() throws Exception { return getAssociationView(null, false); }
    /** Loads or discovers a view using an optional cache.
     * @param path optional cache file
     * @return whether discovery occurred
     * @throws Exception for XML or protocol failure */
    public boolean getAssociationView(Path path) throws Exception { return getAssociationView(path, false); }
    /** Loads or discovers the association asynchronously.
     * @param path optional cache file
     * @param forceRefresh ignore cache
     * @return cancellable result indicating whether discovery occurred */
    public CompletableFuture<Boolean> getAssociationViewAsync(Path path, boolean forceRefresh) {
        return execute(() -> {
            if (!forceRefresh && path != null && Files.exists(path)) {
                GXDLMSObjectCollection loaded = GXDLMSObjectCollection.load(path.toString());
                checkCancelled(); client.getObjects().clear(); client.getObjects().addAll(loaded);
                associationViewLoaded = true; return false;
            }
            boolean discovered = !associationViewLoaded || forceRefresh;
            association(forceRefresh);
            if (path != null) {
                GXXmlWriterSettings settings = new GXXmlWriterSettings(); settings.setValues(false);
                client.getObjects().save(path.toString(), settings);
            }
            return discovered;
        }, true);
    }
    /** Releases an application association without closing transport.
     * @throws Exception for release failure */
    public void release() throws Exception { blocking(releaseAsync()); }
    /** Releases an association asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> releaseAsync() {
        return execute(() -> { releaseCore(); return null; }, false);
    }
    /** Sends release for an established non-pre-established association.
     * @throws Exception for release failure */
    private void releaseCore() throws Exception {
        if (connected && media.isOpen() && !client.isPreEstablishedConnection()) { exchangeCore(client.releaseRequest()); }
    }
    /** Disconnects the protocol link without closing transport.
     * @throws Exception for disconnect failure */
    public void disconnect() throws Exception { blocking(disconnectAsync()); }
    /** Disconnects the protocol link asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> disconnectAsync() { return execute(() -> { disconnectCore(); return null; }, false); }
    /** Sends protocol disconnect when supported and resets association state.
     * @throws Exception for disconnect failure */
    private void disconnectCore() throws Exception {
        try {
            if (media.isOpen() && !client.isPreEstablishedConnection()) {
                GXReplyData reply = new GXReplyData(); packet(client.disconnectRequest(), reply);
            }
        } finally { connected = false; associationViewLoaded = false; }
    }
    /** Closes the meter connection; this reader can subsequently reconnect.
     * @throws Exception for release, disconnect or closure failure */
    public void closeConnection() throws Exception { blocking(closeConnectionAsync()); }
    /** Closes a reusable connection asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> closeConnectionAsync() {
        return execute(() -> { closeCore(); return null; }, false);
    }
    /** Asynchronously closes a reusable connection, matching the C# CloseAsync lifecycle.
     * @return a cancellable future completing with {@code null} after the connection closes */
    public CompletableFuture<Void> closeAsync() { return closeConnectionAsync(); }
    /** Releases, disconnects and closes media, preserving the primary failure.
     * @throws Exception for shutdown failure */
    private void closeCore() throws Exception {
        Exception failure = null;
        try {
            if (connected && media.isOpen()) {
                try { releaseCore(); } catch (Exception ex) { failure = ex; }
                try { disconnectCore(); } catch (Exception ex) {
                    if (failure == null) { failure = ex; } else { failure.addSuppressed(ex); }
                }
                // DISC/UA ends the binary session. B0 is only used during optical sign-on recovery.
            }
        } finally {
            try { invalidateConnection(); }
            catch (Exception ex) { if (failure == null) { failure = ex; } else { failure.addSuppressed(ex); } }
        }
        if (failure != null) { throw failure; }
    }
    /** Disposes this reader terminally without disposing caller-owned media/client.
     * @throws Exception for shutdown failure */
    @Override public void close() throws Exception { blocking(disposeAsync()); }
    /** Terminally disposes this reader and detaches callbacks.
     * @return the shared, uncancellable future completing with {@code null} after serialized shutdown,
     *         or exceptionally with a release, disconnect or transport cleanup failure */
    public CompletableFuture<Void> disposeAsync() {
        if (inCallback.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException(Messages.get("CallbackReentry")));
        }
        CompletableFuture<Void> existing = disposal.get();
        if (existing != null) { return existing; }
        CompletableFuture<Void> completion = new CompletableFuture<>() {
            /** Cleanup owns transport resources and cannot be canceled by an observer. */
            @Override public boolean cancel(boolean mayInterruptIfRunning) { return false; }
        };
        if (!disposal.compareAndSet(null, completion)) { return disposal.get(); }
        execute(() -> {
            try { closeCore(); }
            finally {
                disposed = true; onTrace = null; onPacketTrace = null; onNotification = null;
                onNotificationReceived = null; onModeE = null; onKeyPathRequested = null;
                options.setInitializeMedia(null); options.setInitializeMediaAsync(null); session.dispose();
            }
            return null;
        }, false).whenComplete((value, failure) -> {
            if (failure == null) { completion.complete(null); }
            else { completion.completeExceptionally(failure); }
        });
        return completion;
    }

    /** Validates one-based indices and optionally enforces local access rights.
     * @param target COSEM object
     * @param index one-based index
     * @param rights per-operation override, or null for reader policy
     * @param operation zero for read, one for write, two for invoke
     * @throws SecurityException for local denial
     * @throws IllegalArgumentException for invalid indices */
    void ensureAccess(GXDLMSObject target, int index, Boolean rights, int operation) {
        Objects.requireNonNull(target);
        if (index < 1 || index > (operation == 2 ? target.getMethodCount() : target.getAttributeCount())) {
            throw new IllegalArgumentException(Messages.get("InvalidIndex"));
        }
        if (!(rights == null ? checkAccessRights : rights)) { return; }
        boolean allowed = GXAccess.allowed(client, target, index, operation);
        if (!allowed) { throw new SecurityException(Messages.get("AccessDenied", operation, target.getLogicalName(), index)); }
    }
    /** Reads and updates one attribute under the default permission policy.
     * @param target COSEM object
     * @param index attribute index
     * @return decoded attribute value
     * @throws Exception for access, protocol or transport failure */
    public Object read(GXDLMSObject target, int index) throws Exception { return read(target, index, null); }
    /** Reads and updates one attribute.
     * @param target COSEM object
     * @param index attribute index
     * @param rights optional local permission override
     * @return decoded attribute value
     * @throws Exception for access, protocol or transport failure */
    public Object read(GXDLMSObject target, int index, Boolean rights) throws Exception { return blocking(readAsync(target, index, rights)); }
    /** Reads an attribute asynchronously with default permissions.
     * @param target COSEM object
     * @param index attribute index
     * @return cancellable future containing the decoded attribute */
    public CompletableFuture<Object> readAsync(GXDLMSObject target, int index) { return readAsync(target, index, null); }
    /** Reads and updates an attribute asynchronously.
     * @param target COSEM object
     * @param index attribute index
     * @param rights optional local permission override
     * @return cancellable future containing the decoded attribute */
    public CompletableFuture<Object> readAsync(GXDLMSObject target, int index, Boolean rights) {
        return execute(() -> {
            ensureAccess(target, index, rights, 0);
            GXReplyData reply = exchangeCore(client.read(target, index));
            if (target.getDataType(index) == DataType.NONE) { target.setDataType(index, reply.getValueType()); }
            return client.updateValue(target, index, reply.getValue());
        }, true);
    }
    /** Writes the object's current attribute value.
     * @param target COSEM object
     * @param index attribute index
     * @throws Exception for access or exchange failure */
    public void write(GXDLMSObject target, int index) throws Exception { blocking(writeAsync(target, index)); }
    /** Writes a candidate only committing its local value after meter acceptance.
     * @param target COSEM object
     * @param index attribute index
     * @param value candidate value, including null
     * @throws Exception for access, validation or exchange failure */
    public void write(GXDLMSObject target, int index, Object value) throws Exception { write(target, index, value, null); }
    /** Writes a candidate with an explicit rights policy.
     * @param target COSEM object
     * @param index attribute index
     * @param value candidate attribute
     * @param rights optional local permission override
     * @throws Exception for validation, access or exchange failure */
    public void write(GXDLMSObject target, int index, Object value, Boolean rights) throws Exception {
        blocking(writeAsync(target, index, value, rights));
    }
    /** Writes the current attribute asynchronously.
     * @param target COSEM object
     * @param index attribute index
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> writeAsync(GXDLMSObject target, int index) { return writeCurrentAsync(target, index, null); }
    /** Writes current value with optional local permission checking.
     * @param target COSEM object
     * @param index attribute index
     * @param rights optional local permission override
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> writeCurrentAsync(GXDLMSObject target, int index, Boolean rights) {
        return execute(() -> { ensureAccess(target, index, rights, 1); exchangeCore(client.write(target, index)); return null; }, true);
    }
    /** Writes the current attribute with an explicit local permission policy.
     * @param target COSEM object
     * @param index attribute index
     * @param rights optional local permission override
     * @throws Exception for access or exchange failure */
    public void writeCurrent(GXDLMSObject target, int index, Boolean rights) throws Exception {
        blocking(writeCurrentAsync(target, index, rights));
    }
    /** Writes a candidate asynchronously using default permissions.
     * @param target COSEM object
     * @param index attribute index
     * @param value candidate value
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> writeAsync(GXDLMSObject target, int index, Object value) { return writeAsync(target, index, value, null); }
    /** Writes a validated cloned candidate, committing only after meter acceptance.
     * @param target COSEM object
     * @param index attribute index
     * @param value candidate value
     * @param rights optional local permission override
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> writeAsync(GXDLMSObject target, int index, Object value, Boolean rights) {
        return execute(() -> {
            ensureAccess(target, index, rights, 1);
            GXDLMSObject candidate = target.clone();
            // Gurux clone() serializes attribute values only; restore addressing and wire metadata.
            candidate.setLogicalName(target.getLogicalName());
            candidate.setShortName(target.getShortName());
            candidate.setVersion(target.getVersion());
            candidate.setDataType(index, target.getDataType(index));
            candidate.setUIDataType(index, target.getUIDataType(index));
            setUserValue(candidate, index, value);
            exchangeCore(client.write(candidate, index));
            setUserValue(target, index, value);
            return null;
        }, true);
    }
    /** Applies a host value without the dependency's receive-side unit scaling.
     * Passing no receive settings selects the object's raw user setter semantics.
     * @param target destination object
     * @param index one-based attribute index
     * @param value host-side value
     * @throws GXDLMSException if the object rejects the value */
    private static void setUserValue(GXDLMSObject target, int index, Object value) {
        ValueEventArgs args = new ValueEventArgs(target, index, 0, null);
        args.setValue(value);
        target.setValue(null, args);
        if (args.getError() != null && args.getError() != ErrorCode.OK) {
            throw new GXDLMSException(args.getError().getValue());
        }
    }
    /** Invokes a typed COSEM action builder.
     * @param target target object
     * @param index method index
     * @param factory request builder
     * @param rights optional local permission override
     * @return decoded method result, possibly null
     * @throws Exception for validation, access or exchange failure */
    public Object method(GXDLMSObject target, int index, GXRequestFactory factory, Boolean rights) throws Exception {
        return blocking(methodAsync(target, index, factory, rights));
    }
    /** Invokes a typed action builder asynchronously.
     * @param target target object
     * @param index method index
     * @param factory request builder executed under session ownership
     * @param rights optional local permission override
     * @return cancellable future containing method result */
    public CompletableFuture<Object> methodAsync(GXDLMSObject target, int index, GXRequestFactory factory, Boolean rights) {
        return execute(() -> { ensureAccess(target, index, rights, 2); return exchangeCore(factory.create(client)).getValue(); }, true);
    }
    /** Invokes a COSEM method with an explicitly typed parameter.
     * @param target target object
     * @param index method index
     * @param value parameter
     * @param type wire type
     * @param rights optional local permission override
     * @return decoded result, possibly null
     * @throws Exception for access or exchange failure */
    public Object method(GXDLMSObject target, int index, Object value, DataType type, Boolean rights) throws Exception {
        return blocking(methodAsync(target, index, value, type, rights));
    }
    /** Invokes a COSEM method using the default local permission policy.
     * @param target target object
     * @param index method index
     * @param value parameter
     * @param type wire type
     * @return decoded result, possibly null
     * @throws Exception for access or exchange failure */
    public Object method(GXDLMSObject target, int index, Object value, DataType type) throws Exception {
        return method(target, index, value, type, null);
    }
    /** Invokes a COSEM method asynchronously with default permissions.
     * @param target target object
     * @param index method index
     * @param value parameter
     * @param type wire type
     * @return cancellable future containing method result */
    public CompletableFuture<Object> methodAsync(GXDLMSObject target, int index, Object value, DataType type) {
        return methodAsync(target, index, value, type, null);
    }
    /** Invokes a COSEM method asynchronously.
     * @param target target object
     * @param index method index
     * @param value parameter
     * @param type wire type
     * @param rights optional local permission override
     * @return cancellable future containing the result */
    public CompletableFuture<Object> methodAsync(GXDLMSObject target, int index, Object value, DataType type, Boolean rights) {
        return methodAsync(target, index, c -> c.method(target, index, value, type), rights);
    }
    /** Reads a list after validating every requested permission before transmission.
     * @param list object and attribute pairs
     * @param rights optional local permission override
     * @throws Exception for access, response or exchange failure */
    public void readList(List<Entry<GXDLMSObject, Integer>> list, Boolean rights) throws Exception { blocking(readListAsync(list, rights)); }
    /** Reads attributes using the default local permission policy.
     * @param list object and attribute pairs
     * @throws Exception for access or exchange failure */
    public void readList(List<Entry<GXDLMSObject, Integer>> list) throws Exception { readList(list, null); }
    /** Reads a list asynchronously, updating objects only after all values arrive.
     * @param list object and attribute pairs
     * @param rights optional local permission override
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> readListAsync(List<Entry<GXDLMSObject, Integer>> list, Boolean rights) {
        return execute(() -> {
            for (Entry<GXDLMSObject, Integer> it : list) { ensureAccess(it.getKey(), it.getValue(), rights, 0); }
            List<Object> values = new ArrayList<>();
            for (byte[] frame : client.readList(list)) {
                GXReplyData reply = new GXReplyData(); dataBlock(frame, reply);
                if (reply.getValue() instanceof List<?> items) { values.addAll(items); }
                else if (reply.getValue() instanceof Object[] items) { values.addAll(Arrays.asList(items)); }
                else { throw new IOException(Messages.get("InvalidResponse")); }
            }
            if (values.size() != list.size()) { throw new IOException(Messages.get("InvalidResponse")); }
            client.updateValues(list, values); return null;
        }, true);
    }
    /** Writes a list's current values after validating every permission.
     * @param list object and attribute pairs
     * @param rights optional local permission override
     * @throws Exception for access or meter failure */
    public void writeList(List<Entry<GXDLMSObject, Integer>> list, Boolean rights) throws Exception { blocking(writeListAsync(list, rights)); }
    /** Writes current values using the default local permission policy.
     * @param list object and attribute pairs
     * @throws Exception for access or exchange failure */
    public void writeList(List<Entry<GXDLMSObject, Integer>> list) throws Exception { writeList(list, null); }
    /** Writes a list asynchronously; validates all per-item reply errors.
     * @param list object and attribute pairs
     * @param rights optional local permission override
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> writeListAsync(List<Entry<GXDLMSObject, Integer>> list, Boolean rights) {
        return execute(() -> {
            for (Entry<GXDLMSObject, Integer> it : list) { ensureAccess(it.getKey(), it.getValue(), rights, 1); }
            for (byte[] frame : client.writeList(list)) {
                GXReplyData reply = new GXReplyData(); dataBlock(frame, reply);
                if (reply.getValue() instanceof List<?> errors) {
                    for (Object error : errors) {
                        int code = error instanceof ErrorCode e ? e.getValue() : ((Number) error).intValue();
                        if (code != 0) { throw new GXDLMSException(code); }
                    }
                }
            }
            return null;
        }, true);
    }
    /** Reads profile entries, preserving the previous buffer if the read fails.
     * @param target profile object
     * @param index first one-based entry
     * @param count entry count
     * @param rights optional local permission override
     * @return decoded rows
     * @throws Exception for access or exchange failure */
    public Object[] readRowsByEntry(GXDLMSProfileGeneric target, int index, int count, Boolean rights) throws Exception {
        return blocking(readRowsByEntryAsync(target, index, count, rights));
    }
    /** Reads selected entries using default permissions.
     * @param target profile object
     * @param index first one-based entry
     * @param count entry count
     * @return decoded rows
     * @throws Exception for access or exchange failure */
    public Object[] readRowsByEntry(GXDLMSProfileGeneric target, int index, int count) throws Exception {
        return readRowsByEntry(target, index, count, null);
    }
    /** Reads profile entries asynchronously.
     * @param target profile object
     * @param index first one-based entry
     * @param count entry count
     * @param rights optional local permission override
     * @return cancellable future containing rows */
    public CompletableFuture<Object[]> readRowsByEntryAsync(GXDLMSProfileGeneric target, int index, int count, Boolean rights) {
        return profile(target, c -> c.readRowsByEntry(target, index, count), rights);
    }
    /** Reads a profile date range, preserving its previous buffer on failure.
     * @param target profile object
     * @param start range start
     * @param end range end
     * @param rights optional local permission override
     * @return decoded rows
     * @throws Exception for access or exchange failure */
    public Object[] readRowsByRange(GXDLMSProfileGeneric target, Date start, Date end, Boolean rights) throws Exception {
        return blocking(readRowsByRangeAsync(target, start, end, rights));
    }
    /** Reads a date range using default permissions.
     * @param target profile object
     * @param start range start
     * @param end range end
     * @return decoded rows
     * @throws Exception for access or exchange failure */
    public Object[] readRowsByRange(GXDLMSProfileGeneric target, Date start, Date end) throws Exception {
        return readRowsByRange(target, start, end, null);
    }
    /** Reads a profile date range asynchronously.
     * @param target profile object
     * @param start range start
     * @param end range end
     * @param rights optional local permission override
     * @return cancellable future containing rows */
    public CompletableFuture<Object[]> readRowsByRangeAsync(GXDLMSProfileGeneric target, Date start, Date end, Boolean rights) {
        return profile(target, c -> c.readRowsByRange(target, start, end), rights);
    }
    /** Performs a selective profile read with buffer rollback.
     * @param target profile object
     * @param factory selective-access request builder
     * @param rights optional local permission override
     * @return cancellable future containing rows */
    private CompletableFuture<Object[]> profile(GXDLMSProfileGeneric target, GXRequestFactory factory, Boolean rights) {
        return execute(() -> {
            ensureAccess(target, 2, rights, 0);
            Object[] previous = target.getBuffer();
            try {
                GXReplyData reply = exchangeCore(factory.create(client));
                target.clearBuffer(); client.updateValue(target, 2, reply.getValue()); return target.getBuffer();
            } catch (Exception ex) {
                target.setBuffer(Arrays.copyOf(previous, previous.length, Object[][].class));
                throw ex;
            }
        }, true);
    }

    /** Transfers, verifies and optionally activates firmware as one serialized workflow.
     * @param target image-transfer object
     * @param identifier image identifier
     * @param image image bytes
     * @param settings update options, or null for defaults
     * @param rights optional local permission override
     * @throws Exception for transfer, status, deadline or cancellation failure */
    public void imageUpdate(GXDLMSImageTransfer target, byte[] identifier, byte[] image,
            GXImageUpdateOptions settings, Boolean rights) throws Exception { blocking(imageUpdateAsync(target, identifier, image, settings, rights)); }
    /** Runs a cancellable complete firmware workflow.
     * @param target image-transfer object
     * @param identifier image identifier
     * @param image image bytes
     * @param settings update options, or null for defaults
     * @param rights optional local permission override
     * @return a cancellable future completing with {@code null} after all requested firmware phases;
     *         validation, permission, transport and image-status failures complete it exceptionally
     * @throws NullPointerException if the identifier or image array is null */
    public CompletableFuture<Void> imageUpdateAsync(GXDLMSImageTransfer target, byte[] identifier, byte[] image,
            GXImageUpdateOptions settings, Boolean rights) {
        byte[] savedIdentifier = Objects.requireNonNull(identifier).clone();
        byte[] savedImage = Objects.requireNonNull(image).clone();
        GXImageUpdateOptions snapshot = settings == null ? new GXImageUpdateOptions() : new GXImageUpdateOptions(settings);
        Consumer<GXImageUpdateProgress> progress = snapshot.getOnProgress();
        if (progress != null) { snapshot.setOnProgress(p -> observe(progress, p)); }
        return execute(() -> { GXImageUpdater.update(this, target, savedIdentifier, savedImage, snapshot, rights); return null; }, true);
    }
    /** Runs a firmware update using default settings and permission policy.
     * @param target image-transfer object
     * @param identifier image identifier
     * @param image image bytes
     * @throws Exception for transfer or status failure */
    public void imageUpdate(GXDLMSImageTransfer target, byte[] identifier, byte[] image) throws Exception {
        imageUpdate(target, identifier, image, null, null);
    }
    /** Generates client and meter certificates through an explicit signing endpoint.
     * @param setup meter security setup
     * @param directory explicit root for keys and certificates
     * @param address Gurux-compatible service URI
     * @throws Exception for cryptographic, file, HTTP or meter failure */
    public void generateCertificates(GXDLMSSecuritySetup setup, Path directory, String address) throws Exception {
        blocking(generateCertificatesAsync(setup, directory, address));
    }
    /** Generates certificates while holding session ownership across the complete workflow.
     * @param setup meter security setup
     * @param directory explicit output root
     * @param address Gurux-compatible signing URI
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> generateCertificatesAsync(GXDLMSSecuritySetup setup, Path directory, String address) {
        return execute(() -> { GXCertificates.generate(this, setup, directory, address); return null; }, false);
    }
    /** Generates certificates using the Gurux signing endpoint; requires network access.
     * @param setup security setup
     * @param directory explicit output root
     * @throws Exception for cryptographic, file, HTTP or meter failure */
    public void generateCertificates(GXDLMSSecuritySetup setup, Path directory) throws Exception {
        blocking(generateCertificatesAsync(setup, directory));
    }
    /** Generates certificates asynchronously using the Gurux signing endpoint.
     * @param setup security setup
     * @param directory explicit output root
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> generateCertificatesAsync(GXDLMSSecuritySetup setup, Path directory) {
        return generateCertificatesAsync(setup, directory, "https://certificates.gurux.fi/api/CertificateGenerator");
    }
    /** Exports meter certificates and closes the connection when finished or failed.
     * @param setup meter security setup
     * @param directory explicit output root
     * @throws Exception for cryptographic, file or meter failure */
    public void exportMeterCertificates(GXDLMSSecuritySetup setup, Path directory) throws Exception {
        blocking(exportMeterCertificatesAsync(setup, directory));
    }
    /** Exports certificates asynchronously as one serialized workflow.
     * @param setup meter security setup
     * @param directory explicit output root
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> exportMeterCertificatesAsync(GXDLMSSecuritySetup setup, Path directory) {
        return execute(() -> { GXCertificates.export(this, setup, directory); return null; }, false);
    }
    /** Reads available objects, saves optional XML and closes the connection.
     * @param path optional output/cache path
     * @param settings XML settings, or null for association-only export
     * @throws Exception for readout, file or cleanup failure */
    public void readAll(Path path, GXXmlWriterSettings settings) throws Exception { blocking(readAllAsync(path, settings)); }
    /** Reads available objects and optionally saves association definitions to XML.
     * @param path optional output/cache path
     * @throws Exception for readout or file failure */
    public void readAll(Path path) throws Exception { readAll(path, null); }
    /** Performs a complete cancellable readout with final connection closure.
     * @param path optional output/cache path
     * @param settings XML settings, or null for association-only export
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> readAllAsync(Path path, GXXmlWriterSettings settings) {
        return execute(() -> { GXReadout.readAll(this, path, settings); return null; }, false);
    }
    /** Reads register scalers and units.
     * @throws Exception for fatal readout failure */
    public void getScalersAndUnits() throws Exception { blocking(getScalersAndUnitsAsync()); }
    /** Reads register scalers and units asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> getScalersAndUnitsAsync() {
        return execute(() -> { GXReadout.getScalersAndUnits(this); return null; }, true);
    }
    /** Reads profile capture-column definitions.
     * @throws Exception for fatal readout failure */
    public void getProfileGenericColumns() throws Exception { blocking(getProfileGenericColumnsAsync()); }
    /** Reads profile capture columns asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> getProfileGenericColumnsAsync() {
        return execute(() -> { GXReadout.getProfileGenericColumns(this); return null; }, true);
    }
    /** Reads selected profile buffers.
     * @param profiles profiles to read
     * @throws Exception for fatal readout failure */
    public void getProfileGenerics(Iterable<GXDLMSProfileGeneric> profiles) throws Exception { blocking(getProfileGenericsAsync(profiles)); }
    /** Reads profiles asynchronously.
     * @param profiles profiles to read
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> getProfileGenericsAsync(Iterable<GXDLMSProfileGeneric> profiles) {
        return execute(() -> { GXReadout.getProfileGenerics(this, profiles); return null; }, true);
    }
    /** Reads and decodes a compact-data object.
     * @param compact compact-data object
     * @throws Exception for read or decode failure */
    public void getCompactData(GXDLMSCompactData compact) throws Exception { blocking(getCompactDataAsync(compact)); }
    /** Reads compact data asynchronously.
     * @param compact compact-data object
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> getCompactDataAsync(GXDLMSCompactData compact) {
        return execute(() -> { GXReadout.getCompactData(this, compact); return null; }, true);
    }
    /** Reads accessible ordinary attributes, reporting recoverable meter errors.
     * @throws Exception for fatal readout failure */
    public void getReadOut() throws Exception { blocking(getReadOutAsync()); }
    /** Reads ordinary object attributes asynchronously.
     * @return a cancellable future completing with {@code null} when the operation finishes */
    public CompletableFuture<Void> getReadOutAsync() {
        return execute(() -> { GXReadout.getReadOut(this); return null; }, true);
    }
    /** Reports a formatted attribute value using the text trace callback.
     * @param value decoded value, possibly null
     * @param index attribute index */
    public void showValue(Object value, int index) { GXReadout.showValue(this, value, index); }
}
