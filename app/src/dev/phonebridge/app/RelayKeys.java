package dev.phonebridge.app;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.spec.ECGenParameterSpec;

import dev.phonebridge.app.bridge.RelayClient;

/**
 * This phone's relay key: EC P-256 in Android's keystore, so the private half never leaves the
 * phone's secure hardware. The relay derives the phone's address from the public half, so the
 * address stays the same across app updates; uninstalling the app deletes the key (and the address).
 *
 * Thumbwire 2 makes the key with key attestation: Android signs a certificate chain, up to
 * Google's root, saying the key is in secure hardware, which app made it (package and signing
 * certificate), and whether the phone's boot is locked and verified. The relay checks that chain
 * at every connect, so only the genuine app on a real phone gets in, with no Play Store needed.
 * Thumbwire 1's key ("thumbwire-relay") was made without attestation, which can't be added later,
 * so updating makes a new key: the phone's address, and so its link for Claude, changes once.
 */
final class RelayKeys implements RelayClient.Signer {
    static final String ALIAS = "thumbwire-relay-v2", OLD_ALIAS = "thumbwire-relay";
    /** Must match attestChallenge in relay/trust.go. */
    static final byte[] CHALLENGE = "thumbwire-relay-v2".getBytes(StandardCharsets.UTF_8);
    private final KeyStore ks;

    RelayKeys() throws Exception {
        ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            try {
                generate(true);
            } catch (Exception e) {
                // A phone without key attestation: the key still works, and the relay's policy for
                // unverified phones decides what it may do.
                Log.w("Thumbwire", "key attestation unavailable: " + e);
                generate(false);
            }
        }
        if (ks.containsAlias(OLD_ALIAS)) ks.deleteEntry(OLD_ALIAS);
    }

    private void generate(boolean attest) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256);
        if (attest) b.setAttestationChallenge(CHALLENGE);
        g.initialize(b.build());
        g.generateKeyPair();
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

    @Override
    public byte[][] chain() throws Exception {
        Certificate[] c = ks.getCertificateChain(ALIAS);
        if (c == null || c.length < 2) return new byte[0][]; // a lone self-signed certificate: no attestation
        byte[][] out = new byte[c.length][];
        for (int i = 0; i < c.length; i++) out[i] = c[i].getEncoded();
        return out;
    }
}
