package com.example.kineto.service;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Builds one self-signed X.509 certificate for the local HTTPS server.
 *
 * The Android SDK has no API to add the extensions a browser requires (subject
 * alternative name, key usage) and this project has no certificate library, so the
 * DER bytes are written here directly.
 *
 * The result parses with CertificateFactory and with OpenSSL.
 */
public final class LocalCertificate {

    private static final String SIGNATURE_ALGORITHM = "SHA256withRSA";
    private static final String OID_SHA256_WITH_RSA = "1.2.840.113549.1.1.11";
    private static final String OID_COMMON_NAME = "2.5.4.3";
    private static final String OID_ORGANISATION = "2.5.4.10";
    private static final String OID_BASIC_CONSTRAINTS = "2.5.29.19";
    private static final String OID_KEY_USAGE = "2.5.29.15";
    private static final String OID_EXT_KEY_USAGE = "2.5.29.37";
    private static final String OID_SUBJECT_ALT_NAME = "2.5.29.17";
    private static final String OID_SUBJECT_KEY_ID = "2.5.29.14";
    private static final String OID_SERVER_AUTH = "1.3.6.1.5.5.7.3.1";

    /** digitalSignature | keyEncipherment | keyCertSign, with 2 unused trailing bits. */
    private static final int KEY_USAGE_BITS = 0xA4;
    private static final int KEY_USAGE_UNUSED_BITS = 2;

    private LocalCertificate() {
    }

    /**
     * Returns the DER encoding of a self-signed RSA certificate.
     *
     * @param keyPair     the key that signs the certificate and belongs to it
     * @param displayName the common name shown in the PC certificate window
     * @param notBefore   first valid moment
     * @param notAfter    last valid moment
     * @param ipAddresses the IPv4 addresses the PC may use to reach this phone
     */
    public static byte[] createSelfSigned(
            KeyPair keyPair,
            String displayName,
            Date notBefore,
            Date notAfter,
            List<String> ipAddresses) throws Exception {

        byte[] name = name(displayName);
        byte[] algorithm = algorithmIdentifier();

        List<byte[]> extensions = new ArrayList<>();
        // A trust anchor needs the CA flag before Windows accepts it as a root.
        extensions.add(extension(OID_BASIC_CONSTRAINTS, true,
                sequence(bool(true))));
        extensions.add(extension(OID_KEY_USAGE, true,
                bitString(KEY_USAGE_UNUSED_BITS, new byte[]{(byte) KEY_USAGE_BITS})));
        extensions.add(extension(OID_EXT_KEY_USAGE, false,
                sequence(oid(OID_SERVER_AUTH))));
        extensions.add(extension(OID_SUBJECT_ALT_NAME, false,
                subjectAltName(ipAddresses)));
        extensions.add(extension(OID_SUBJECT_KEY_ID, false,
                octetString(sha1(keyPair.getPublic().getEncoded()))));

        byte[] tbs = sequence(
                explicit(0, integer(BigInteger.valueOf(2))),
                integer(serialNumber()),
                algorithm,
                name,
                validity(notBefore, notAfter),
                name,
                keyPair.getPublic().getEncoded(),
                explicit(3, sequence(extensions.toArray(new byte[0][]))));

        Signature signer = Signature.getInstance(SIGNATURE_ALGORITHM);
        signer.initSign(keyPair.getPrivate());
        signer.update(tbs);
        byte[] signature = signer.sign();

        return sequence(tbs, algorithm, bitString(0, signature));
    }

    /** Colon-separated uppercase SHA-256 fingerprint of a DER certificate. */
    public static String sha256Fingerprint(byte[] der) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(der);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < hash.length; i++) {
            if (i > 0) {
                out.append(':');
            }
            out.append(String.format("%02X", hash[i]));
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- certificate parts

    private static byte[] name(String displayName) {
        String commonName = displayName == null || displayName.trim().isEmpty()
                ? "Kineto"
                : displayName.trim();
        byte[] rdn = sequence(oid(OID_COMMON_NAME), utf8(commonName));
        byte[] organisation = sequence(oid(OID_ORGANISATION), utf8("Kineto"));
        return sequence(set(rdn, organisation));
    }

    private static byte[] algorithmIdentifier() {
        return sequence(oid(OID_SHA256_WITH_RSA), new byte[]{0x05, 0x00});
    }

    private static byte[] validity(Date notBefore, Date notAfter) {
        return sequence(time(notBefore), time(notAfter));
    }

    private static byte[] subjectAltName(List<String> ipAddresses) {
        List<byte[]> entries = new ArrayList<>();
        for (String ip : ipAddresses) {
            byte[] raw = ipv4(ip);
            if (raw != null) {
                entries.add(tlv(0x87, raw));
            }
        }
        // Chrome accepts a certificate for an IP without a DNS name, but the
        // localhost entry makes the same file valid on the phone itself.
        entries.add(tlv(0x82, "localhost".getBytes(StandardCharsets.US_ASCII)));
        return sequence(entries.toArray(new byte[0][]));
    }

    private static byte[] extension(String oid, boolean critical, byte[] value) {
        if (critical) {
            return sequence(oid(oid), bool(true), octetString(value));
        }
        return sequence(oid(oid), octetString(value));
    }

    private static BigInteger serialNumber() {
        return new BigInteger(63, new SecureRandom()).add(BigInteger.ONE);
    }

    private static byte[] ipv4(String address) {
        String[] parts = address == null ? new String[0] : address.split("\\.");
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        try {
            for (int i = 0; i < 4; i++) {
                int value = Integer.parseInt(parts[i]);
                if (value < 0 || value > 255) {
                    return null;
                }
                out[i] = (byte) value;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    private static byte[] time(Date date) {
        SimpleDateFormat format = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        int year = Integer.parseInt(new SimpleDateFormat("yyyy", Locale.US)
                .format(date));
        // UTCTime covers 1950..2049 only; anything later needs GeneralizedTime.
        if (year >= 1950 && year <= 2049) {
            return tlv(0x17, format.format(date).getBytes(StandardCharsets.US_ASCII));
        }
        SimpleDateFormat general = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
        general.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x18, general.format(date).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] sha1(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(data);
    }

    // ---------------------------------------------------------------- DER primitives

    private static byte[] sequence(byte[]... parts) {
        return tlv(0x30, concat(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tlv(0x31, concat(parts));
    }

    private static byte[] explicit(int tagNumber, byte[] value) {
        return tlv(0xA0 + tagNumber, value);
    }

    private static byte[] integer(BigInteger value) {
        return tlv(0x02, value.toByteArray());
    }

    private static byte[] bool(boolean value) {
        return tlv(0x01, new byte[]{(byte) (value ? 0xFF : 0x00)});
    }

    private static byte[] octetString(byte[] value) {
        return tlv(0x04, value);
    }

    private static byte[] bitString(int unusedBits, byte[] value) {
        byte[] body = new byte[value.length + 1];
        body[0] = (byte) unusedBits;
        System.arraycopy(value, 0, body, 1, value.length);
        return tlv(0x03, body);
    }

    private static byte[] utf8(String value) {
        return tlv(0x0C, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeBase128(body, Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            writeBase128(body, Long.parseLong(parts[i]));
        }
        return tlv(0x06, body.toByteArray());
    }

    private static void writeBase128(ByteArrayOutputStream out, long value) {
        int groups = 1;
        long copy = value;
        while (copy >= 0x80) {
            groups++;
            copy >>= 7;
        }
        for (int i = groups - 1; i >= 0; i--) {
            int part = (int) ((value >> (7 * i)) & 0x7F);
            out.write(i == 0 ? part : part | 0x80);
        }
    }

    private static byte[] tlv(int tag, byte[] value) {
        byte[] length = length(value.length);
        byte[] out = new byte[1 + length.length + value.length];
        out[0] = (byte) tag;
        System.arraycopy(length, 0, out, 1, length.length);
        System.arraycopy(value, 0, out, 1 + length.length, value.length);
        return out;
    }

    private static byte[] length(int value) {
        if (value < 0x80) {
            return new byte[]{(byte) value};
        }
        int bytes = 1;
        int copy = value;
        while ((copy >>= 8) != 0) {
            bytes++;
        }
        byte[] out = new byte[bytes + 1];
        out[0] = (byte) (0x80 | bytes);
        for (int i = 0; i < bytes; i++) {
            out[bytes - i] = (byte) ((value >> (8 * i)) & 0xFF);
        }
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }
}
