package dev.phonebridge.app.adb;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLSocket;

/**
 * Wireless debugging pairing ("Pair device with pairing code"), as in AOSP
 * packages/modules/adb/pairing_connection + pairing_auth:
 * TLS 1.3 -> export 64 bytes of keying material ("adb-label\0") -> SPAKE2 with
 * password = code + exported key -> AES-128-GCM (HKDF-SHA256) encrypted PeerInfo exchange.
 */
public final class AdbPairing {
    private static final byte[] CLIENT_NAME = "adb pair client\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SERVER_NAME = "adb pair server\0".getBytes(StandardCharsets.US_ASCII);
    private static final int PEER_INFO_SIZE = 8192;

    public static final class Result {
        public final String guid;
        Result(String guid) { this.guid = guid; }
    }

    /** Pair with the device at host:port using the 6-digit code. Throws with a readable message on failure. */
    public static Result pair(String host, int port, String code, AdbKey key) throws Exception {
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(host, port), 10000);
            plain.setSoTimeout(20000);
            // Pairing needs the RFC 5705 keying-material exporter: public API from Android 12;
            // on Android 11 the app's bundled Conscrypt provides the TLS socket and the exporter.
            boolean legacy = android.os.Build.VERSION.SDK_INT < 31;
            SSLSocket tls = (SSLSocket) (legacy ? key.sslContext(LegacyTls.provider()) : key.sslContext())
                    .getSocketFactory().createSocket(plain, host, port, true);
            tls.setUseClientMode(true);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.startHandshake();
            byte[] ekm = legacy ? LegacyTls.exportKeyingMaterial(tls, "adb-label\0", 64)
                    : android.net.ssl.SSLSockets.exportKeyingMaterial(tls, "adb-label\0", null, 64);
            if (ekm == null || ekm.length != 64) throw new IOException("TLS key export failed");
            byte[] codeBytes = code.getBytes(StandardCharsets.US_ASCII);
            byte[] password = new byte[codeBytes.length + ekm.length];
            System.arraycopy(codeBytes, 0, password, 0, codeBytes.length);
            System.arraycopy(ekm, 0, password, codeBytes.length, ekm.length);

            InputStream in = tls.getInputStream();
            OutputStream out = tls.getOutputStream();
            Spake2 spake = new Spake2(true, CLIENT_NAME, SERVER_NAME);
            byte[] msg = spake.generateMessage(password);
            writePacket(out, 0, msg);
            byte[][] reply = readPacket(in);
            if (reply[0][0] != 0) throw new IOException("unexpected pairing packet " + reply[0][0]);
            byte[] secret = spake.processMessage(reply[1]);
            byte[] aesKey = hkdfSha256(secret, "adb pairing_auth aes-128-gcm key".getBytes(StandardCharsets.US_ASCII), 16);

            byte[] pub = (key.publicKeyString() + "\0").getBytes(StandardCharsets.US_ASCII);
            byte[] info = new byte[PEER_INFO_SIZE];
            info[0] = 0; // ADB_RSA_PUB_KEY
            System.arraycopy(pub, 0, info, 1, Math.min(pub.length, PEER_INFO_SIZE - 1));
            writePacket(out, 1, gcm(Cipher.ENCRYPT_MODE, aesKey, 0, info));
            byte[][] peer;
            try {
                peer = readPacket(in);
            } catch (IOException e) {
                throw new IOException("Wrong pairing code (or the pairing dialog was closed).");
            }
            byte[] plainPeer;
            try {
                plainPeer = gcm(Cipher.DECRYPT_MODE, aesKey, 0, peer[1]);
            } catch (Exception e) {
                throw new IOException("Wrong pairing code.");
            }
            int end = 1;
            while (end < plainPeer.length && plainPeer[end] != 0) end++;
            return new Result(new String(plainPeer, 1, end - 1, StandardCharsets.US_ASCII));
        }
    }

    private static void writePacket(OutputStream out, int type, byte[] payload) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN);
        h.put((byte) 1).put((byte) type).putInt(payload.length);
        out.write(h.array());
        out.write(payload);
        out.flush();
    }

    private static byte[][] readPacket(InputStream in) throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte version = d.readByte();
        byte type = d.readByte();
        int len = d.readInt();
        if (version != 1 || len <= 0 || len > PEER_INFO_SIZE * 2) throw new IOException("bad pairing header");
        byte[] payload = new byte[len];
        d.readFully(payload);
        return new byte[][]{{type}, payload};
    }

    private static byte[] gcm(int mode, byte[] key, long seq, byte[] data) throws Exception {
        byte[] nonce = new byte[12];
        for (int i = 0; i < 8; i++) nonce[i] = (byte) (seq >>> (8 * i));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return c.doFinal(data);
    }

    static byte[] hkdfSha256(byte[] ikm, byte[] info, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        byte[] okm = new byte[len];
        byte[] t = new byte[0];
        int pos = 0;
        for (int i = 1; pos < len; i++) {
            mac.update(t);
            mac.update(info);
            mac.update((byte) i);
            t = mac.doFinal();
            int n = Math.min(t.length, len - pos);
            System.arraycopy(t, 0, okm, pos, n);
            pos += n;
        }
        return okm;
    }
}
