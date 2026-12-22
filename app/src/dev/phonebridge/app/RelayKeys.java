package dev.phonebridge.app;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

import dev.phonebridge.app.bridge.RelayClient;

/**
 * This phone's relay key: EC P-256 in Android's keystore, so the private half never leaves the
 * phone's secure hardware. The relay derives the phone's address from the public half, so the
 * address stays the same across app updates; uninstalling the app deletes the key (and the address).
 */
final class RelayKeys implements RelayClient.Signer {
    static final String ALIAS = "thumbwire-relay";
    private final KeyStore ks;

    RelayKeys() throws Exception {
        ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build());
            g.generateKeyPair();
        }
    }

    @Override
    public byte[] publicKey() throws Exception {
        return ks.getCertificate(ALIAS).getPublicKey().getEncoded();
    }

    @Override
    public byte[] sign(byte[] data) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign((PrivateKey) ks.getKey(ALIAS, null));
        s.update(data);
        return s.sign();
    }
}
