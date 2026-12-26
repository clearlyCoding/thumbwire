package dev.phonebridge.app;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

import dev.phonebridge.app.bridge.PhoneCert;

/**
 * The key for this phone's private link: Claude's encrypted connections end here on the phone.
 * EC P-256 in Android's keystore, so the private half can't be copied off the phone, not even by
 * this app. Its certificate is public and kept in a file.
 */
final class TlsKeys implements PhoneCert.Keys {
    static final String ALIAS = "thumbwire-tls-v1";
    private final File file;
    private KeyStore ks;

    TlsKeys(Context ctx) { file = new File(ctx.getFilesDir(), "private-link.cert"); }

    private synchronized KeyStore ks() throws Exception {
        if (ks != null) return ks;
        KeyStore k = KeyStore.getInstance("AndroidKeyStore");
        k.load(null);
        if (!k.containsAlias(ALIAS)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    // Android's TLS hashes by itself and asks the key to sign the hash (NONE).
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .build());
            g.generateKeyPair();
        }
        return ks = k;
    }

    @Override
    public PrivateKey privateKey() throws Exception { return (PrivateKey) ks().getKey(ALIAS, null); }

    @Override
    public byte[] publicKey() throws Exception { return ks().getCertificate(ALIAS).getPublicKey().getEncoded(); }

    @Override
    public byte[] sign(byte[] data) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(privateKey());
        s.update(data);
        return s.sign();
    }

    @Override
    public byte[][] savedChain() throws Exception {
        if (!file.exists()) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            int n = in.readInt();
            if (n < 1 || n > 6) return null;
            byte[][] out = new byte[n][];
            for (int i = 0; i < n; i++) {
                int len = in.readInt();
                if (len < 1 || len > 65536) return null;
                in.readFully(out[i] = new byte[len]);
            }
            return out;
        }
    }

    @Override
    public void saveChain(byte[][] chain) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeInt(chain.length);
        for (byte[] c : chain) {
            d.writeInt(c.length);
            d.write(c);
        }
        File tmp = new File(file.getPath() + ".new");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(b.toByteArray());
            o.getFD().sync();
        }
        if (!tmp.renameTo(file)) throw new IOException("couldn't save the certificate");
    }
}
