package dev.phonebridge.app.adb;

import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Date;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * The app's adb identity: an RSA-2048 key, its adb public-key string (adbkey.pub format)
 * and a self-signed certificate for TLS (Wireless debugging authenticates the certificate's key).
 */
public final class AdbKey {
    public final PrivateKey priv;
    public final RSAPublicKey pub;
    public final X509Certificate cert;
    public final String name;

    private AdbKey(PrivateKey priv, RSAPublicKey pub, X509Certificate cert, String name) {
        this.priv = priv;
        this.pub = pub;
        this.cert = cert;
        this.name = name;
    }

    /** Load the key from dir, creating it on first use. */
    public static synchronized AdbKey loadOrCreate(File dir, String name) throws Exception {
        File f = new File(dir, "adbkey.pk8");
        PrivateKey priv;
        if (f.exists()) {
            priv = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(f.toPath())));
        } else {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
            KeyPair kp = g.generateKeyPair();
            priv = kp.getPrivate();
            File tmp = new File(dir, "adbkey.pk8.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(priv.getEncoded());
            }
            if (!tmp.renameTo(f)) throw new IOException("could not save adb key");
        }
        // Some Conscrypt versions load a PKCS#8 key as a plain RSAPrivateKey (no CRT fields), so the
        // public exponent is not always available; the key was generated with F4.
        BigInteger e = priv instanceof RSAPrivateCrtKey ? ((RSAPrivateCrtKey) priv).getPublicExponent() : RSAKeyGenParameterSpec.F4;
        RSAPublicKey pub = (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(((RSAPrivateKey) priv).getModulus(), e));
        X509Certificate cert = selfSigned(priv, pub);
        return new AdbKey(priv, pub, cert, name);
    }

    /** adbkey.pub format: base64(RSAPublicKey struct, little-endian words) + " " + name. */
    public String publicKeyString() {
        BigInteger n = pub.getModulus();
        int words = 64;
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(2 * 32 * words).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words);
        b.putInt(n0inv.intValue());
        b.put(le(n, 256));
        b.put(le(rr, 256));
        b.putInt(pub.getPublicExponent().intValue());
        return Base64.encodeToString(b.array(), Base64.NO_WRAP) + " " + name;
    }

    private static byte[] le(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[len];
        for (int i = 0; i < len && i < be.length; i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    /** PKCS#1 v1.5 signature over a 20-byte token treated as a SHA-1 digest (legacy adb AUTH). */
    public byte[] signToken(byte[] token) throws Exception {
        byte[] prefix = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};
        byte[] in = new byte[prefix.length + token.length];
        System.arraycopy(prefix, 0, in, 0, prefix.length);
        System.arraycopy(token, 0, in, prefix.length, token.length);
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(priv);
        s.update(in);
        return s.sign();
    }

    /** TLS 1.3 context presenting our certificate and accepting any server certificate. */
    public SSLContext sslContext() throws Exception {
        return sslContext(null);
    }

    /** Same, from the given JSSE provider (null: the platform default). */
    public SSLContext sslContext(java.security.Provider provider) throws Exception {
        TrustManager[] trustAll = {new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] c, String a) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = provider == null ? SSLContext.getInstance("TLSv1.3") : SSLContext.getInstance("TLSv1.3", provider);
        ctx.init(new KeyManager[]{new AlwaysOurKey(priv, cert)}, trustAll, null);
        return ctx;
    }

    /**
     * Always presents our certificate. A phone that enforces adb authentication (every real phone)
     * sends, in its TLS certificate request, a "CA list" holding the fingerprints of the keys it
     * accepts. Android's stock key manager reads those as certificate authorities, finds that our
     * self-signed certificate was issued by none of them, and sends no certificate at all, so the
     * phone hangs up. The phone checks the key itself, so the issuer list must be ignored.
     */
    static final class AlwaysOurKey extends javax.net.ssl.X509ExtendedKeyManager {
        private static final String ALIAS = "adb";
        private final PrivateKey key;
        private final X509Certificate cert;

        AlwaysOurKey(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.cert = cert;
        }

        @Override public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers, java.net.Socket socket) { return ALIAS; }
        @Override public String chooseEngineClientAlias(String[] keyType, java.security.Principal[] issuers, javax.net.ssl.SSLEngine engine) { return ALIAS; }
        @Override public String chooseServerAlias(String keyType, java.security.Principal[] issuers, java.net.Socket socket) { return null; }
        @Override public String chooseEngineServerAlias(String keyType, java.security.Principal[] issuers, javax.net.ssl.SSLEngine engine) { return null; }
        @Override public String[] getClientAliases(String keyType, java.security.Principal[] issuers) { return new String[]{ALIAS}; }
        @Override public String[] getServerAliases(String keyType, java.security.Principal[] issuers) { return null; }
        @Override public X509Certificate[] getCertificateChain(String alias) { return ALIAS.equals(alias) ? new X509Certificate[]{cert} : null; }
        @Override public PrivateKey getPrivateKey(String alias) { return ALIAS.equals(alias) ? key : null; }
    }

    // ------------------------------------------------------------------ minimal X.509 builder

    private static X509Certificate selfSigned(PrivateKey priv, RSAPublicKey pub) throws Exception {
        byte[] sha256WithRsa = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.nul());
        byte[] name = Der.seq(
                Der.set(Der.seq(Der.oid("2.5.4.6"), Der.printable("US"))),
                Der.set(Der.seq(Der.oid("2.5.4.10"), Der.utf8("Android"))),
                Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8("Adb"))));
        long now = System.currentTimeMillis();
        byte[] validity = Der.seq(Der.time(new Date(now - 86400000L)), Der.time(new Date(now + 3650L * 86400000L)));
        byte[] spki = pub.getEncoded(); // SubjectPublicKeyInfo DER
        byte[] tbs = Der.seq(
                Der.explicit(0, Der.integer(BigInteger.valueOf(2))), // v3
                Der.integer(BigInteger.ONE),
                sha256WithRsa, name, validity, name, spki);
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(priv);
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] certDer = Der.seq(tbs, sha256WithRsa, Der.bitString(sig));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
    }

    /** Just enough DER to build a certificate. */
    static final class Der {
        static byte[] tlv(int tag, byte[] content) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(tag);
            int len = content.length;
            if (len < 0x80) {
                o.write(len);
            } else if (len < 0x100) {
                o.write(0x81);
                o.write(len);
            } else if (len < 0x10000) {
                o.write(0x82);
                o.write(len >> 8);
                o.write(len & 0xff);
            } else {
                o.write(0x83);
                o.write(len >> 16);
                o.write((len >> 8) & 0xff);
                o.write(len & 0xff);
            }
            o.write(content, 0, content.length);
            return o.toByteArray();
        }

        static byte[] cat(byte[]... parts) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            for (byte[] p : parts) o.write(p, 0, p.length);
            return o.toByteArray();
        }

        static byte[] seq(byte[]... parts) { return tlv(0x30, cat(parts)); }
        static byte[] set(byte[]... parts) { return tlv(0x31, cat(parts)); }
        static byte[] integer(BigInteger v) { return tlv(0x02, v.toByteArray()); }
        static byte[] nul() { return new byte[]{0x05, 0x00}; }
        static byte[] printable(String s) { return tlv(0x13, s.getBytes(java.nio.charset.StandardCharsets.US_ASCII)); }
        static byte[] utf8(String s) { return tlv(0x0c, s.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        static byte[] explicit(int n, byte[] inner) { return tlv(0xa0 | n, inner); }

        static byte[] bitString(byte[] bits) {
            byte[] c = new byte[bits.length + 1];
            System.arraycopy(bits, 0, c, 1, bits.length);
            return tlv(0x03, c);
        }

        static byte[] time(Date d) {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return tlv(0x17, f.format(d).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }

        static byte[] oid(String dotted) {
            String[] p = dotted.split("\\.");
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(Integer.parseInt(p[0]) * 40 + Integer.parseInt(p[1]));
            for (int i = 2; i < p.length; i++) {
                long v = Long.parseLong(p[i]);
                byte[] tmp = new byte[10];
                int n = 0;
                tmp[n++] = (byte) (v & 0x7f);
                v >>= 7;
                while (v > 0) {
                    tmp[n++] = (byte) (0x80 | (v & 0x7f));
                    v >>= 7;
                }
                for (int j = n - 1; j >= 0; j--) o.write(tmp[j]);
            }
            return tlv(0x06, o.toByteArray());
        }
    }
}
