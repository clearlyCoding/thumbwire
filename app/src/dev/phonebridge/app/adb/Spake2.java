package dev.phonebridge.app.adb;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * SPAKE2 over Ed25519, bit-compatible with BoringSSL's spake25519 (the PAKE behind
 * "Pair device with pairing code"). Speed doesn't matter here: it runs once per pairing.
 * Extended twisted-Edwards coordinates, BigInteger arithmetic.
 */
public final class Spake2 {
    static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    static final BigInteger L = BigInteger.ONE.shiftLeft(252).add(new BigInteger("27742317777372353535851937790883648493"));
    static final BigInteger D = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    static final BigInteger I = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
    static final BigInteger TWO_D = D.shiftLeft(1).mod(P);

    static final class Pt {
        final BigInteger x, y, z, t;
        Pt(BigInteger x, BigInteger y, BigInteger z, BigInteger t) { this.x = x; this.y = y; this.z = z; this.t = t; }
    }

    static final Pt ZERO = new Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);
    static final Pt B;
    static final Pt M = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"));
    static final Pt N = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"));

    static {
        BigInteger by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);
        BigInteger bx = xrecover(by, 0);
        B = new Pt(bx, by, BigInteger.ONE, bx.multiply(by).mod(P));
    }

    private final boolean alice;
    private final byte[] myName, theirName;
    private BigInteger priv, pwScalar;
    private byte[] pwHash, myMsg;

    public Spake2(boolean alice, byte[] myName, byte[] theirName) {
        this.alice = alice;
        this.myName = myName;
        this.theirName = theirName;
    }

    public byte[] generateMessage(byte[] password) throws Exception {
        byte[] r = new byte[64];
        new SecureRandom().nextBytes(r);
        priv = leInt(r).mod(L).shiftLeft(3); // reduce, then multiply by the cofactor
        Pt p = mul(priv, B);
        pwHash = MessageDigest.getInstance("SHA-512").digest(password);
        BigInteger s = leInt(pwHash).mod(L);
        // BoringSSL "password scalar hack": add l, 2l, 4l so the scalar is a multiple of 8.
        BigInteger order = L;
        for (int bit = 1; bit <= 4; bit <<= 1) {
            if (s.testBit(Integer.numberOfTrailingZeros(bit))) s = s.add(order);
            order = order.shiftLeft(1);
        }
        pwScalar = s;
        Pt mask = mul(pwScalar, alice ? M : N);
        myMsg = encode(add(p, mask));
        return myMsg.clone();
    }

    public byte[] processMessage(byte[] theirMsg) throws Exception {
        Pt q = decode(theirMsg);
        Pt peersMask = mul(pwScalar, alice ? N : M);
        Pt qExt = add(q, neg(peersMask));
        byte[] dh = encode(mul(priv, qExt));
        MessageDigest h = MessageDigest.getInstance("SHA-512");
        if (alice) {
            lp(h, myName); lp(h, theirName); lp(h, myMsg); lp(h, theirMsg);
        } else {
            lp(h, theirName); lp(h, myName); lp(h, theirMsg); lp(h, myMsg);
        }
        lp(h, dh);
        lp(h, pwHash);
        return h.digest();
    }

    private static void lp(MessageDigest h, byte[] data) {
        long n = data.length;
        byte[] len = new byte[8];
        for (int i = 0; i < 8; i++) {
            len[i] = (byte) (n & 0xff);
            n >>>= 8;
        }
        h.update(len);
        h.update(data);
    }

    // ------------------------------------------------------------------ curve arithmetic

    static Pt add(Pt a, Pt b) {
        BigInteger A = a.y.subtract(a.x).multiply(b.y.subtract(b.x)).mod(P);
        BigInteger Bv = a.y.add(a.x).multiply(b.y.add(b.x)).mod(P);
        BigInteger C = a.t.multiply(TWO_D).multiply(b.t).mod(P);
        BigInteger Dv = a.z.shiftLeft(1).multiply(b.z).mod(P);
        BigInteger E = Bv.subtract(A), F = Dv.subtract(C), G = Dv.add(C), H = Bv.add(A);
        return new Pt(E.multiply(F).mod(P), G.multiply(H).mod(P), F.multiply(G).mod(P), E.multiply(H).mod(P));
    }

    static Pt neg(Pt a) {
        return new Pt(a.x.negate().mod(P), a.y, a.z, a.t.negate().mod(P));
    }

    static Pt mul(BigInteger k, Pt p) {
        Pt r = ZERO;
        for (int i = k.bitLength() - 1; i >= 0; i--) {
            r = add(r, r);
            if (k.testBit(i)) r = add(r, p);
        }
        return r;
    }

    static byte[] encode(Pt p) {
        BigInteger zi = p.z.modInverse(P);
        BigInteger x = p.x.multiply(zi).mod(P), y = p.y.multiply(zi).mod(P);
        BigInteger v = y;
        if (x.testBit(0)) v = v.setBit(255);
        byte[] out = new byte[32];
        byte[] be = v.toByteArray();
        for (int i = 0; i < 32 && i < be.length; i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    static Pt decode(byte[] b) {
        BigInteger v = leInt(b);
        int sign = v.testBit(255) ? 1 : 0;
        BigInteger y = v.clearBit(255);
        if (y.compareTo(P) >= 0) throw new IllegalArgumentException("point out of range");
        BigInteger x = xrecover(y, sign);
        return new Pt(x, y, BigInteger.ONE, x.multiply(y).mod(P));
    }

    static BigInteger xrecover(BigInteger y, int sign) {
        BigInteger yy = y.multiply(y).mod(P);
        BigInteger xx = yy.subtract(BigInteger.ONE).multiply(D.multiply(yy).add(BigInteger.ONE).modInverse(P)).mod(P);
        BigInteger x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
        if (!x.multiply(x).subtract(xx).mod(P).equals(BigInteger.ZERO)) x = x.multiply(I).mod(P);
        if (!x.multiply(x).subtract(xx).mod(P).equals(BigInteger.ZERO))
            throw new IllegalArgumentException("not a curve point");
        if ((x.testBit(0) ? 1 : 0) != sign) x = P.subtract(x);
        return x;
    }

    static BigInteger leInt(byte[] b) {
        byte[] be = new byte[b.length + 1];
        for (int i = 0; i < b.length; i++) be[be.length - 1 - i] = b[i];
        return new BigInteger(be);
    }

    static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }
}
