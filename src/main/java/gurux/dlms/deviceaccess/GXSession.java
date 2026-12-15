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
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Serializes complete meter workflows without holding a monitor during asynchronous I/O. */
final class GXSession {
    /** Native transport aborted when the active operation is canceled. */
    private final IGXAsyncMedia media;
    /** Independent session worker; never use the common pool for blocking waits. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gurux-deviceaccess");
        t.setDaemon(true);
        return t;
    });
    /** Active worker operation, also allowing helper workflows to call reader methods inline. */
    private final ThreadLocal<Operation<?>> current = new ThreadLocal<>();
    /** Prevents new operations after terminal disposal. */
    private final AtomicBoolean disposed = new AtomicBoolean();
    /** Creates a session for caller-owned media.
     * @param media asynchronous transport */
    GXSession(IGXAsyncMedia media) { this.media = media; }

    /** Submits an entire operation; queued cancellation does not affect active I/O.
     * @param <T> result type
     * @param action checked session workflow
     * @return cancellable result */
    <T> CompletableFuture<T> submit(GXCheckedSupplier<T> action) {
        if (current.get() != null) {
            try { check(); return CompletableFuture.completedFuture(action.get()); }
            catch (Exception ex) { return CompletableFuture.failedFuture(ex); }
        }
        if (disposed.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException(Messages.get("Disposed")));
        }
        Operation<T> operation = new Operation<>();
        try {
            worker.execute(() -> {
                if (operation.cancellationRequested) { return; }
                current.set(operation);
                synchronized (operation.lifecycle) { operation.active.set(true); }
                T value = null;
                Throwable failure = null;
                try {
                    check();
                    if (disposed.get()) { throw new IllegalStateException(Messages.get("Disposed")); }
                    value = action.get();
                } catch (Throwable ex) {
                    failure = ex;
                } finally {
                    // Complete cancellation cleanup before another queued operation owns the connection.
                    CompletableFuture<Void> closing;
                    boolean startClose = false;
                    synchronized (operation.lifecycle) {
                        operation.active.set(false);
                        closing = operation.closing.get();
                        if (operation.cancellationRequested && closing == null) {
                            closing = new CompletableFuture<>();
                            operation.closing.set(closing);
                            startClose = true;
                        }
                    }
                    if (startClose) { operation.startClose(closing); }
                    if (closing != null) {
                        try { closing.get(); }
                        catch (Exception ignored) { /* transport failure cannot prevent worker cleanup */ }
                    }
                    current.remove();
                }
                T completedValue = value;
                Throwable completedFailure = failure;
                // User continuations must neither borrow this operation nor block its dedicated worker.
                CompletableFuture.runAsync(() -> {
                    operation.complete(completedValue, completedFailure);
                });
            });
        } catch (RejectedExecutionException ex) {
            operation.complete(null, new IllegalStateException(Messages.get("Disposed"), ex));
        }
        return operation.result;
    }

    /** Checks the worker operation or calling thread for cancellation.
     * @throws CancellationException if canceled */
    void check() {
        Operation<?> operation = current.get();
        if (Thread.currentThread().isInterrupted() || (operation != null && operation.cancellationRequested)) {
            throw new CancellationException();
        }
    }

    /** Captures the active operation for callbacks running on other threads.
     * @return cancellation token for the current operation */
    GXCancellationToken token() {
        Operation<?> operation = current.get();
        return () -> {
            if (operation.cancellationRequested || Thread.currentThread().isInterrupted()) {
                throw new CancellationException();
            }
        };
    }

    /** Awaits native I/O while connecting cancellation to the underlying future.
     * @param <T> result type
     * @param future native operation
     * @param timeout positive remaining milliseconds
     * @return completed result
     * @throws Exception for transport failure, timeout or interruption */
    <T> T await(CompletableFuture<T> future, long timeout) throws Exception {
        Operation<?> operation = current.get();
        if (operation != null) { operation.pending.set(future); }
        try {
            check();
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception exception) { throw exception; }
            throw new CompletionException(cause);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw ex;
        } finally {
            if (operation != null) { operation.pending.compareAndSet(future, null); }
        }
    }

    /** Marks disposal after the serialized terminal action and drains rejected queued work. */
    void dispose() { disposed.set(true); worker.shutdown(); }

    /** Tracks cancellation separately for each queued or active action.
     * @param <T> result type */
    private final class Operation<T> {
        /** Guards only active-to-idle transitions and close publication; never held during I/O. */
        private final Object lifecycle = new Object();
        /** Cancellation is visible before public CompletableFuture callbacks are invoked. */
        private volatile boolean cancellationRequested;
        /** Normal completion reservation protected by lifecycle, competing atomically with cancellation. */
        private boolean completionClaimed;
        /** True only while this action owns the worker. */
        private final AtomicBoolean active = new AtomicBoolean();
        /** Native await currently owned by this action. */
        private final AtomicReference<CompletableFuture<?>> pending = new AtomicReference<>();
        /** Shutdown triggered by active cancellation. */
        private final AtomicReference<CompletableFuture<Void>> closing = new AtomicReference<>();
        /** Reserves normal completion before invoking user continuations outside all locks.
         * @param value successful value
         * @param failure failure cause, or null */
        private void complete(T value, Throwable failure) {
            synchronized (lifecycle) {
                if (cancellationRequested || completionClaimed) { return; }
                completionClaimed = true;
            }
            if (failure == null) { result.complete(value); }
            else { result.completeExceptionally(failure); }
        }
        /** Starts native cleanup after its canonical placeholder was published under the lifecycle lock.
         * @param placeholder shared cleanup completion */
        private void startClose(CompletableFuture<Void> placeholder) {
            try {
                media.closeAsync().whenComplete((value, failure) -> {
                    if (failure == null) { placeholder.complete(null); }
                    else { placeholder.completeExceptionally(failure); }
                });
            } catch (RuntimeException ex) { placeholder.completeExceptionally(ex); }
        }
        /** Cancellable public result. */
        private final CompletableFuture<T> result = new CompletableFuture<>() {
            /** {@inheritDoc} */
            @Override public boolean cancel(boolean mayInterruptIfRunning) {
                CompletableFuture<Void> cleanup = null;
                CompletableFuture<?> io = null;
                synchronized (lifecycle) {
                    if (cancellationRequested) { return true; }
                    if (completionClaimed || isDone()) { return false; }
                    cancellationRequested = true;
                    if (active.get()) {
                        if (closing.get() == null) {
                            cleanup = new CompletableFuture<>(); closing.set(cleanup);
                        }
                        io = pending.get();
                    }
                }
                if (cleanup != null) { startClose(cleanup); }
                if (io != null) { io.cancel(true); }
                return super.cancel(mayInterruptIfRunning);
            }
        };
        /** Creates a per-action cancellation owner. */
        private Operation() { }
    }
}
