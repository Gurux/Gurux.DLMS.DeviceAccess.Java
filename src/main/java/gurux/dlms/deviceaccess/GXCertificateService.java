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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gurux.dlms.asn.GXCertificateRequest;
import gurux.dlms.asn.GXx509Certificate;

/** Stateless bounded asynchronous certificate-service transport. */
final class GXCertificateService {
    /** Shared transport; requests never follow redirects or accept cookies. */
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    /** Prevents construction of the stateless helper. */
    private GXCertificateService() { }
    /** Resolves a complete localized diagnostic.
     * @param key resource identifier
     * @return localized diagnostic */
    static String message(final String key) {
        return ResourceBundle.getBundle("gurux.dlms.deviceaccess.Certificates", Locale.getDefault()).getString(key);
    }
    /** Creates a P-256 signing request using the standard JCA algorithm name.
     * Works around Gurux 4.0.97 using an enum name as its JCA signature name.
     * @param pair P-256 key pair
     * @param subject distinguished subject name
     * @return cryptographically signed CSR
     * @throws Exception if signing or encoding fails */
    static gurux.dlms.asn.GXPkcs10 createRequest(final java.security.KeyPair pair, final String subject) throws Exception {
        gurux.dlms.asn.GXPkcs10 request = new gurux.dlms.asn.GXPkcs10();
        request.setAlgorithm(gurux.dlms.asn.enums.X9ObjectIdentifier.IdECPublicKey);
        request.setPublicKey(pair.getPublic());
        request.setSubject(subject);
        request.setSignatureAlgorithm(gurux.dlms.asn.enums.HashAlgorithm.SHA_256_WITH_ECDSA);
        request.setSignature(new byte[0]);
        gurux.dlms.asn.GXAsn1Sequence encoded = (gurux.dlms.asn.GXAsn1Sequence)
                gurux.dlms.asn.GXAsn1Converter.fromByteArray(request.getEncoded());
        byte[] signed = gurux.dlms.asn.GXAsn1Converter.toByteArray(encoded.get(0));
        java.security.Signature signer = java.security.Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate());
        signer.update(signed);
        request.setSignature(signer.sign());
        return new gurux.dlms.asn.GXPkcs10(request.getEncoded());
    }
    /** Submits signing requests; cancellation and the deadline cancel body reception.
     * @param address HTTP or HTTPS service endpoint
     * @param requests ordered signing requests
     * @param timeout positive complete-request deadline, including streamed bodies
     * @param maximum positive maximum response bytes
     * @return future completing with public-key-validated certificates in request order
     * @throws IllegalArgumentException if limits or certificate types are invalid */
    static CompletableFuture<GXx509Certificate[]> request(final String address,
            final List<GXCertificateRequest> requests, final Duration timeout, final int maximum) {
        if (timeout == null || timeout.isNegative() || timeout.isZero() || maximum <= 0) {
            throw new IllegalArgumentException(message("InvalidLimits"));
        }
        JsonArray items = new JsonArray();
        for (GXCertificateRequest request : requests) {
            JsonObject item = new JsonObject();
            int usage;
            switch (request.getCertificateType()) {
            case DIGITAL_SIGNATURE: usage = 1; break;
            case KEY_AGREEMENT: usage = 16; break;
            case TLS: usage = 17; break;
            default: throw new IllegalArgumentException(message("InvalidType"));
            }
            item.addProperty("KeyUsage", usage);
            item.addProperty("CSR", request.getCertificate().toDer());
            if (request.getExtendedKeyUsage() != null && !request.getExtendedKeyUsage().isEmpty()) {
                int extended = 0;
                for (gurux.dlms.asn.enums.ExtendedKeyUsage value : request.getExtendedKeyUsage()) {
                    extended |= value.getValue();
                }
                item.addProperty("ExtendedKeyUsage", extended);
            }
            items.add(item);
        }
        JsonObject envelope = new JsonObject();
        envelope.add("Certificates", items);
        HttpRequest message = HttpRequest.newBuilder(URI.create(address)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(envelope.toString())).build();
        BoundedBody body = new BoundedBody(maximum);
        CompletableFuture<HttpResponse<byte[]>> network = HTTP.sendAsync(message, info -> {
            if (info.statusCode() < 200 || info.statusCode() >= 300) {
                body.fail(new IOException(new java.text.MessageFormat(message("HttpStatus"), Locale.getDefault()).format(new Object[] { info.statusCode() })));
            } else if (info.headers().firstValueAsLong("Content-Length").orElse(0) > maximum) {
                body.fail(new IOException(message("ResponseTooLarge")));
            }
            return body;
        });
        // HttpClient's dependent futures may cancel their network before marking themselves canceled.
        // Keep the public cancellation state independent so network completion cannot win that race.
        CompletableFuture<GXx509Certificate[]> result = new CompletableFuture<>();
        network.whenComplete((response, failure) -> {
            if (failure != null) { result.completeExceptionally(failure); }
            else {
                try { result.complete(parse(response.body(), requests)); }
                catch (RuntimeException ex) { result.completeExceptionally(ex); }
            }
        });
        result.orTimeout(timeout.toNanos(), TimeUnit.NANOSECONDS);
        result.whenComplete((value, error) -> {
            if (error != null || result.isCancelled()) {
                body.fail(error == null ? new java.util.concurrent.CancellationException() : error);
                network.cancel(true);
            }
        });
        return result;
    }
    /** Validates envelope cardinality, certificate encoding and corresponding public keys.
     * @param bytes bounded UTF-8 JSON document
     * @param requests original ordered requests
     * @return validated certificate array
     * @throws IllegalArgumentException for invalid envelopes or mismatching public keys */
    private static GXx509Certificate[] parse(final byte[] bytes, final List<GXCertificateRequest> requests) {
        JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        JsonElement values = null;
        if (root.isJsonObject()) {
            for (var entry : root.getAsJsonObject().entrySet()) {
                if (entry.getKey().equalsIgnoreCase("Certificates")) {
                    values = entry.getValue();
                    break;
                }
            }
        }
        if (values == null || !values.isJsonArray() || values.getAsJsonArray().size() != requests.size()) {
            throw new IllegalArgumentException(message("InvalidResponse"));
        }
        GXx509Certificate[] result = new GXx509Certificate[requests.size()];
        for (int index = 0; index < result.length; ++index) {
            JsonElement value = values.getAsJsonArray().get(index);
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(message("InvalidResponse"));
            }
            GXx509Certificate certificate = GXx509Certificate.fromDer(value.getAsString());
            if (!Arrays.equals(certificate.getPublicKey().getEncoded(), requests.get(index).getCertificate().getPublicKey().getEncoded())) {
                throw new IllegalArgumentException(message("PublicKeyMismatch"));
            }
            result[index] = certificate;
        }
        return result;
    }
    /** Flow subscriber that cancels network reception before exceeding the byte bound. */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        /** Maximum accepted byte count. */
        private final int maximum;
        /** Bounded in-memory body. */
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        /** Completes only when the entire body arrives. */
        private final CompletableFuture<byte[]> completion = new CompletableFuture<>();
        /** Active subscription, published for cancellation from the deadline thread. */
        private volatile Flow.Subscription subscription;
        /** Creates the subscriber.
         * @param limit maximum response bytes */
        BoundedBody(final int limit) { maximum = limit; }
        /** {@inheritDoc} */
        @Override public CompletionStage<byte[]> getBody() { return completion; }
        /** {@inheritDoc} */
        @Override public void onSubscribe(final Flow.Subscription value) {
            subscription = value;
            if (completion.isDone()) { value.cancel(); } else { value.request(1); }
        }
        /** {@inheritDoc} */
        @Override public void onNext(final List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > maximum - output.size()) {
                    fail(new IOException(message("ResponseTooLarge")));
                    return;
                }
                byte[] data = new byte[buffer.remaining()];
                buffer.get(data);
                output.writeBytes(data);
            }
            subscription.request(1);
        }
        /** {@inheritDoc} */
        @Override public void onError(final Throwable error) { fail(error); }
        /** {@inheritDoc} */
        @Override public void onComplete() { completion.complete(output.toByteArray()); }
        /** Fails reception and cancels the HTTP body subscription.
         * @param error cause exposed through the future */
        void fail(final Throwable error) {
            completion.completeExceptionally(error);
            Flow.Subscription value = subscription;
            if (value != null) { value.cancel(); }
        }
    }
}
