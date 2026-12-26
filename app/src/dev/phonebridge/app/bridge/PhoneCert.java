package dev.phonebridge.app.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

/**
 * The certificate for this phone's own host name. The key is made on the phone and never leaves
 * it; the relay only gets a signing request (PKCS #10), has the certificate issued and sends it
 * back. So only this phone can answer Claude's encrypted connections. Plain Java.
 */
public final class PhoneCert {
    /** The phone's TLS key and where its certificate is kept. */
    public interface Keys {
        PrivateKey privateKey() throws Exception;

        /** The public half, as X.509 SubjectPublicKeyInfo (EC P-256). */
        byte[] publicKey() throws Exception;

        /** SHA256withECDSA with the private half. */
        byte[] sign(byte[] data) throws Exception;

        /** The certificate chain saved last (DER, leaf first), or null. */
        byte[][] savedChain() throws Exception;

        void saveChain(byte[][] chain) throws Exception;
    }

    private PhoneCert() {}

    // ------------------------------------------------------------------ the signing request

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream(), out = new ByteArrayOutputStream();
        for (byte[] p : parts) body.write(p, 0, p.length);
        int n = body.size();
        out.write(tag);
        if (n < 128) out.write(n);
        else if (n < 256) {
            out.write(0x81);
            out.write(n);
        } else {
            out.write(0x82);
            out.write(n >>> 8);
            out.write(n);
        }
        out.write(body.toByteArray(), 0, n);
        return out.toByteArray();
    }

    private static final byte[] EXTENSION_REQUEST = {0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x09, 0x0e};
    private static final byte[] SUBJECT_ALT_NAME = {0x06, 0x03, 0x55, 0x1d, 0x11};
    private static final byte[] ECDSA_WITH_SHA256 = {0x06, 0x08, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x04, 0x03, 0x02};

    /** A request for a certificate for exactly this host name and the phone's key. */
    static byte[] request(String host, Keys keys) throws Exception {
        byte[] names = der(0x30, der(0x82, host.getBytes(StandardCharsets.US_ASCII)));
        byte[] extensions = der(0x30, der(0x30, SUBJECT_ALT_NAME, der(0x04, names)));
        byte[] info = der(0x30, new byte[]{0x02, 0x01, 0x00}, der(0x30), keys.publicKey(),
                der(0xa0, der(0x30, EXTENSION_REQUEST, der(0x31, extensions))));
        byte[] sig = keys.sign(info);
        return der(0x30, info, der(0x30, ECDSA_WITH_SHA256), der(0x03, new byte[]{0}, sig));
    }

    // ------------------------------------------------------------------ the certificate

    /** The chain, checked: for this phone's key and this name, valid now, each signed by the next. */
    static X509Certificate[] check(byte[][] chain, String host, Keys keys) throws Exception {
        if (chain == null || chain.length == 0 || chain.length > 6) throw new IOException("no certificate");
        CertificateFactory f = CertificateFactory.getInstance("X.509");
        X509Certificate[] out = new X509Certificate[chain.length];
        for (int i = 0; i < chain.length; i++) out[i] = (X509Certificate) f.generateCertificate(new ByteArrayInputStream(chain[i]));
        if (!Arrays.equals(out[0].getPublicKey().getEncoded(), keys.publicKey())) throw new IOException("the certificate is for another key");
        Collection<List<?>> names = out[0].getSubjectAlternativeNames();
        if (names == null || names.size() != 1 || !host.equals(names.iterator().next().get(1))) throw new IOException("the certificate is for another name");
        out[0].checkValidity();
        for (int i = 0; i + 1 < out.length; i++) out[i].verify(out[i + 1].getPublicKey());
        return out;
    }

    /** Renew once two thirds of its life are over. */
    static boolean due(X509Certificate c, long now) {
        long from = c.getNotBefore().getTime(), to = c.getNotAfter().getTime();
        return now > from + (to - from) / 3 * 2;
    }

    static SSLContext context(X509Certificate[] chain, PrivateKey key) throws Exception {
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(new KeyManager[]{new OneKey(chain, key)}, null, null);
        return c;
    }

    /** Always this key and chain. */
    private static final class OneKey extends X509ExtendedKeyManager {
        private final X509Certificate[] chain;
        private final PrivateKey key;

        OneKey(X509Certificate[] chain, PrivateKey key) {
            this.chain = chain;
            this.key = key;
        }

        @Override public String[] getServerAliases(String type, Principal[] issuers) { return new String[]{"phone"}; }
        @Override public String chooseServerAlias(String type, Principal[] issuers, Socket s) { return type.startsWith("EC") ? "phone" : null; }
        @Override public String chooseEngineServerAlias(String type, Principal[] issuers, SSLEngine e) { return type.startsWith("EC") ? "phone" : null; }
        @Override public String[] getClientAliases(String type, Principal[] issuers) { return null; }
        @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket s) { return null; }
        @Override public X509Certificate[] getCertificateChain(String alias) { return chain.clone(); }
        @Override public PrivateKey getPrivateKey(String alias) { return key; }
    }
}
