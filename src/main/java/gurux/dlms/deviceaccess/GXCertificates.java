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

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import gurux.dlms.GXDLMSConverter;
import gurux.dlms.asn.GXAsn1Converter;
import gurux.dlms.asn.GXCertificateRequest;
import gurux.dlms.asn.GXPkcs10;
import gurux.dlms.asn.GXPkcs8;
import gurux.dlms.asn.GXx509Certificate;
import gurux.dlms.asn.enums.Ecc;
import gurux.dlms.ecdsa.GXEcdsa;
import gurux.dlms.enums.Authentication;
import gurux.dlms.objects.GXDLMSCertificateInfo;
import gurux.dlms.objects.GXDLMSSecuritySetup;
import gurux.dlms.objects.enums.CertificateEntity;
import gurux.dlms.objects.enums.CertificateType;

/** Certificate workflows executed exclusively by the owning reader session worker. */
final class GXCertificates {
    /** Prevents construction of the stateless helper. */
    private GXCertificates() { }
    /** Generates client and meter keys, signs requests, imports and verifies certificates.
     * The initialized connection remains open. Cryptography and file writes are synchronous;
     * cancellation is checked between those operations.
     * @param reader owning serialized session
     * @param setup meter security setup
     * @param directory explicit output root
     * @param address certificate-service endpoint
     * @throws Exception if authentication, meter, HTTP, validation or file operations fail */
    static void generate(final GXDLMSReader reader, final GXDLMSSecuritySetup setup,
            final Path directory, final String address) throws Exception {
        Objects.requireNonNull(setup);
        Path root = prepare(directory);
        if (reader.getClient().getAuthentication().getValue() < Authentication.LOW.getValue()) {
            throw new IllegalArgumentException(GXCertificateService.message("HighAuthentication"));
        }
        reader.initializeConnection(null);
        reader.read(setup, 3, null);
        reader.read(setup, 4, null);
        reader.read(setup, 5, null);
        byte[] title = setup.getClientSystemTitle();
        if (title == null || title.length != 8) {
            title = reader.getClient().getCiphering().getSystemTitle();
        }
        final byte[] clientTitle = title;
        List<GXCertificateRequest> requests = new ArrayList<>();
        for (CertificateType type : List.of(CertificateType.DIGITAL_SIGNATURE, CertificateType.KEY_AGREEMENT)) {
            reader.checkCancelled();
            KeyPair pair = GXEcdsa.generateKeyPair(Ecc.P256);
            new GXPkcs8(pair).save(resolve(root, GXAsn1Converter.getFilePath(Ecc.P256, type, clientTitle)));
            requests.add(new GXCertificateRequest(type,
                    GXCertificateService.createRequest(pair, GXAsn1Converter.systemTitleToSubject(clientTitle))));
        }
        for (CertificateType type : List.of(CertificateType.DIGITAL_SIGNATURE, CertificateType.KEY_AGREEMENT)) {
            reader.method(setup, 4, client -> setup.generateKeyPair(client, type), null);
        }
        for (CertificateType type : List.of(CertificateType.DIGITAL_SIGNATURE, CertificateType.KEY_AGREEMENT)) {
            GXPkcs10 request = new GXPkcs10(bytes(reader.method(setup, 5,
                    client -> setup.generateCertificate(client, type), null)));
            if (!Arrays.equals(GXAsn1Converter.systemTitleFromSubject(request.getSubject()), setup.getServerSystemTitle())) {
                throw new IllegalArgumentException(GXCertificateService.message("SubjectMismatch"));
            }
            requests.add(new GXCertificateRequest(type, request));
        }
        GXDLMSReaderOptions options = reader.getReaderOptions();
        GXx509Certificate[] certificates = reader.await(GXCertificateService.request(address, requests,
                options.getCertificateServiceTimeout(), options.getCertificateServiceMaxResponseBytes()));
        for (GXx509Certificate certificate : certificates) {
            reader.checkCancelled();
            certificate.save(resolve(root, GXx509Certificate.getFilePath(certificate)));
        }
        for (GXx509Certificate certificate : certificates) {
            reader.method(setup, 6, client -> setup.importCertificate(client, certificate), null);
        }
        for (GXx509Certificate certificate : certificates) {
            byte[] certificateTitle = GXAsn1Converter.systemTitleFromSubject(certificate.getSubject());
            CertificateEntity entity;
            if (Arrays.equals(certificateTitle, setup.getServerSystemTitle())) {
                entity = CertificateEntity.SERVER;
            } else if (Arrays.equals(certificateTitle, clientTitle)) {
                entity = CertificateEntity.CLIENT;
            } else {
                throw new IllegalArgumentException(GXCertificateService.message("SubjectMismatch"));
            }
            verify(bytes(reader.method(setup, 7, client -> setup.exportCertificateByEntity((gurux.dlms.secure.GXDLMSSecureClient) client, entity,
                    GXDLMSConverter.keyUsageToCertificateType(certificate.getKeyUsage()), certificateTitle), null)), certificate);
            verify(bytes(reader.method(setup, 7, client -> setup.exportCertificateBySerial((gurux.dlms.secure.GXDLMSSecureClient) client,
                    certificate.getSerialNumber(), certificate.getIssuerRaw()), null)), certificate);
        }
        reader.checkCancelled();
    }
    /** Exports certificate records and always closes the connection.
     * @param reader owning serialized session
     * @param setup meter security setup
     * @param directory explicit output root
     * @throws Exception if meter communication, validation, closing or file writing fails */
    static void export(final GXDLMSReader reader, final GXDLMSSecuritySetup setup, final Path directory) throws Exception {
        Objects.requireNonNull(setup);
        Path root = prepare(directory);
        Exception failure = null;
        try {
            reader.initializeConnection(null);
            reader.read(setup, 3, null);
            reader.read(setup, 5, null);
            reader.read(setup, 6, null);
            for (GXDLMSCertificateInfo info : setup.getCertificates()) {
                GXx509Certificate certificate = new GXx509Certificate(bytes(reader.method(setup, 7,
                        client -> setup.exportCertificateBySerial((gurux.dlms.secure.GXDLMSSecureClient) client, info.getSerialNumber(), info.getIssuerRaw()), null)));
                if (!certificate.getSerialNumber().equals(info.getSerialNumber())
                        || !Arrays.equals(certificate.getIssuerRaw(), info.getIssuerRaw())) {
                    throw new IllegalArgumentException(GXCertificateService.message("InvalidCertificate"));
                }
                reader.checkCancelled();
                certificate.save(resolve(root, GXx509Certificate.getFilePath(certificate)));
            }
        } catch (Exception ex) {
            failure = ex;
            throw ex;
        } finally {
            try { reader.closeConnection(); } catch (Exception ex) {
                if (failure != null) { failure.addSuppressed(ex); } else { throw ex; }
            }
        }
    }
    /** Creates Gurux key and certificate directories below an explicit root.
     * @param directory output root
     * @return absolute normalized output root
     * @throws Exception if the output root is invalid or inaccessible */
    private static Path prepare(final Path directory) throws Exception {
        Path root = Objects.requireNonNull(directory).toAbsolutePath().normalize();
        for (String name : List.of("Keys", "Keys384", "Certificates", "Certificates384")) {
            Files.createDirectories(root.resolve(name));
        }
        return root;
    }
    /** Resolves a Gurux relative filename inside the selected output directory.
     * @param root normalized absolute output root
     * @param relative library-generated relative filename
     * @return checked destination path
     * @throws IllegalArgumentException if the path escapes the output root */
    private static Path resolve(final Path root, final Path relative) {
        Path result = root.resolve(relative).normalize();
        if (!result.startsWith(root)) {
            throw new IllegalArgumentException(GXCertificateService.message("InvalidPath"));
        }
        return result;
    }
    /** Requires a meter result containing DER bytes.
     * @param value method result
     * @return encoded bytes
     * @throws IllegalArgumentException if the result is not a byte array */
    private static byte[] bytes(final Object value) {
        if (!(value instanceof byte[])) {
            throw new IllegalArgumentException(GXCertificateService.message("InvalidValue"));
        }
        return (byte[]) value;
    }
    /** Compares all exported DER bytes, rather than just the certificate serial number.
     * @param exported exported certificate encoding
     * @param expected previously imported certificate
     * @throws IllegalArgumentException if the certificates differ */
    private static void verify(final byte[] exported, final GXx509Certificate expected) {
        if (!Arrays.equals(new GXx509Certificate(exported).getEncoded(), expected.getEncoded())) {
            throw new IllegalArgumentException(GXCertificateService.message("InvalidCertificate"));
        }
    }
}
