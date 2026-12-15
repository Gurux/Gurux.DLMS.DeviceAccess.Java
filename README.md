# Gurux DLMS DeviceAccess Java

The library manages DLMS/COSEM connections, attribute and list reads/writes,
methods, profiles, XML association caches, certificates and firmware updates.
Applications supply a `GXDLMSSecureClient` and an `IGXAsyncMedia`; the library
does not depend on a concrete network/serial transport or a UI framework.

## Use

This blocking example runs on an application worker thread. Configure the
client's addressing, authentication, ciphering and interface before calling it.

```java
import gurux.common.IGXAsyncMedia;
import gurux.dlms.deviceaccess.GXDLMSConnectOptions;
import gurux.dlms.deviceaccess.GXDLMSReader;
import gurux.dlms.deviceaccess.GXDLMSReaderOptions;
import gurux.dlms.objects.GXDLMSData;
import gurux.dlms.secure.GXDLMSSecureClient;

public static Object readValue(GXDLMSSecureClient client, IGXAsyncMedia media)
        throws Exception {
    GXDLMSReaderOptions options = new GXDLMSReaderOptions();
    options.setWaitTime(5000);
    options.setRetryCount(3);
    try (GXDLMSReader reader = new GXDLMSReader(client, media, options)) {
        GXDLMSConnectOptions connection = new GXDLMSConnectOptions();
        connection.setReadAssociationView(false);
        reader.connect(connection);
        GXDLMSData value = new GXDLMSData("1.0.0.0.0.255");
        return reader.read(value, 2, false);
    }
}
```

With discovery enabled (the default), use objects from
`reader.getClient().getObjects()` so local rights match the association.
Each operation accepts an optional `Boolean` rights override: `null` uses the
reader policy, `false` bypasses local checks, and `true` enforces them. The meter
always checks its own permissions. Local denial raises `SecurityException`;
meter denial raises `GXDLMSException`.

Asynchronous operations return `CompletableFuture`. Cancel the **original
operation future** to abort active I/O; canceling a derived `thenApply` or
`thenCompose` future does not automatically cancel its source in Java.

```java
var pending = reader.readAsync(target, 2);
pending.thenAccept(value -> display(value));
// Later, if needed:
pending.cancel(true);
```

Every reader serializes complete workflows, including request creation and
mutable protocol counters. Do not share the same client/media between readers
or access them concurrently outside the reader. Native asynchronous media I/O is
awaited on one daemon session worker. Public future continuations run outside
that worker. Synchronous methods block; avoid them on UI/event threads.

`closeConnection()` / `closeConnectionAsync()` / `closeAsync()` release and close
a reusable connection. `close()` (including try-with-resources) and
`disposeAsync()` terminally release the reader. Disposal is idempotent and its
cleanup cannot be canceled. The reader closes but never disposes caller-owned
media or client objects. Accepted, already-open transports are reused.

## V.44 compression

Use a `gurux.dlms.deviceaccess.GXDeviceAccessClient` with `GXDLMSReader` for
protected messages. Gurux DLMS registers the compression handler at
client construction. Existing plain `GXDLMSSecureClient` instances keep their
original behavior. Maven resolves `org.gurux:gurux.compression:1.0.3` from Central.

```java
GXDeviceAccessClient client = new GXDeviceAccessClient(true);
client.getCompressionOptions().setEnableCompression(true);
```

Configure security and meter addresses as usual. Outgoing compression is
disabled by default. Each message uses a fresh V.44 encoder or decoder.

## Raw transport

Use a separate reader for caller-managed framing. Call `prepareTransportAsync()`
to open closed media with the configured initializer or Mode E negotiation.
An open transport is already considered prepared. `executeRawTransportAsync`
opens closed media directly and passes the media and cancellation token to
your callback. Supply a receive deadline and return a completion stage.
A null result represents expected silence. Neither operation creates an association.

## Connection and optical settings

`GXDLMSConnectOptions` configures handshake timeouts, invocation-counter logical
name, pre-established connections, association discovery and optical timings.
Options are copied when setup executes and retained for reconnect. Normal
operations and discovery use the constructor timeout after the handshake.
Timeouts are never automatically replayed: the meter may have executed a request.
Only explicit `REJECTED` replies are retried, with the configured total attempt
count. Incomplete/canceled exchanges close and invalidate the connection.

For `HDLC_WITH_MODE_E`, configure `reader.setOnModeE(...)`. The callback returns
a `CompletionStage<Void>`, uses the supplied media directly, honors cancellation
and leaves switching/recovery transport operations ready for the next exchange:

| Operation | Host responsibility | Baud rate |
| --- | --- | --- |
| `INIT_MODE_E` | Configure 7E1 before opening | 300 |
| `SWITCH_MODE_E` | Apply 8N1, reopen if needed, leave open | Negotiated rate |
| `DISCONNECT_MODE_E` | Send SOH B0 ETX CR LF and consume the reply | 0 |
| `RECOVER_MODE_E` | Recover DTR/RTS and framing | 9600 |

Alternatively set exactly one `initializeMedia` or `initializeMediaAsync`
callback in reader options. This replaces built-in optical negotiation. Host
callbacks must use bounded I/O, return promptly, and never invoke reader
operations. Cooperative cancellation is exposed as
`cancellation.throwIfCancellationRequested()`.

## Profiles, readout and firmware

`readRowsByEntry` and `readRowsByRange` preserve the previous profile buffer on
failure. Candidate-value `write` validates a clone and updates the original only
after the meter accepts it. Register candidate values use host units; the Gurux
encoder applies the corresponding wire scaler.

`getAssociationView(path, false)` loads an existing XML cache or discovers and
saves it. `ensureAssociationView(true)` forces rediscovery. Manually populated
objects do not imply that discovery completed; set `associationViewLoaded` only
for a previously read view. `readAll(path, settings)` closes the connection even
if export fails. Its default XML export includes definitions only; use
`GXXmlWriterSettings.setValues(true)` to include values. Specialized methods
read register scalers, profile columns/rows and compact data separately.

```java
GXImageUpdateOptions update = new GXImageUpdateOptions();
update.setResume(true);
update.setVerify(true);
update.setActivate(true);
update.setOnProgress(progress -> report(progress.getStage(),
        progress.getTransferredBlocks(), progress.getTotalBlocks()));
var transfer = reader.imageUpdateAsync(imageTransfer, identifier, firmware,
        update, false);
```

Firmware arrays and options are snapshotted on submission. Missing blocks are
retried within a bounded count. Resume requires matching identifier and size.
Verification/activation poll actual status under whole-phase deadlines;
activation reconnects after reboot without resending the activation action.
Default polling is one second and phase deadlines are 30 minutes; each phase
deadline must not exceed 4,294,967,294 milliseconds. Progress callback failures
are isolated. For transfer only, disable both verification and activation.

## Certificates and callbacks

`generateCertificates(setup, directory[, address])` generates client keys and
meter CSRs, calls a Gurux-compatible signing endpoint, imports certificates and
verifies exports. `exportMeterCertificates(setup, directory)` exports and closes
the connection. Output is confined to the explicit root's `Keys`, `Keys384`,
`Certificates` and `Certificates384` directories. Cryptographic/file calls are
synchronous, with cancellation checks between stages.

HTTP requests share a pooled client, default to 100 seconds and a 1 MiB JSON
limit, and propagate cancellation. The deadline includes chunked response bodies.
Returned certificates must match the requested public keys. Tests use local HTTP
only; running tests never submits a real certificate-signing request.

The application handles client key events and invokes `requestKeyPath(parameter)`
after configuring `setOnKeyPathRequested(...)`; no selected path is cached and
the reader does not subscribe to the client's key events.

`setOnTrace`, `setOnPacketTrace` and image progress are observers whose runtime
exceptions are ignored. Text tracing defaults to off; packet tracing is
independent. Structured/XML notification handlers, key selection and initializers
propagate errors. Callbacks execute inline without a UI synchronization context;
marshal UI changes yourself. Notifications must be consumed before returning.
There is no implicit console or trace-file output.

Messages use Java `ResourceBundle` files under
`src/main/resources/gurux/dlms/deviceaccess`. English is the fallback; add matching
locale bundles to translate complete messages.

## Licensing and support

The library is available under GPL-2.0-only or a separate Gurux commercial
license. See [LICENSE](LICENSE) and the
[commercial licensing reference](LICENSES/LicenseRef-Gurux-Commercial).
The reference file does not grant a commercial license.

Project information and support: [Gurux](https://www.gurux.fi/),
[Gurux forum](https://www.gurux.fi/forum).
