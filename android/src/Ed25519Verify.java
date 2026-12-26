package studio.prism.deck;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.Arrays;

// Pure-Java RFC 8032 Ed25519 signature verifier.
// Works on Android API 26+ (Android platform Ed25519 JCA only arrived in API 33).
public final class Ed25519Verify {
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger D2 = D.shiftLeft(1).mod(P);
    private static final BigInteger SQRT_M1 = BigInteger.valueOf(2)
            .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
    private static final BigInteger EXP_P5_8 = P.subtract(BigInteger.valueOf(5)).shiftRight(3);

    private static final Point BASE;
    static {
        BigInteger by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);
        BigInteger bx = recoverX(by, 0);
        BASE = new Point(bx, by, BigInteger.ONE, bx.multiply(by).mod(P));
    }

    private Ed25519Verify() {}

    private static final class Point {
        final BigInteger x, y, z, t;
        Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
            this.x = x; this.y = y; this.z = z; this.t = t;
        }
    }

    private static final Point IDENTITY = new Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

    private static BigInteger decodeLittleEndian(byte[] b, int off, int len) {
        byte[] be = new byte[len];
        for (int i = 0; i < len; i++) be[len - 1 - i] = b[off + i];
        return new BigInteger(1, be);
    }

    private static BigInteger recoverX(BigInteger y, int sign) {
        if (y.compareTo(P) >= 0) return null;
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
        BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);
        BigInteger v3 = v.multiply(v).mod(P).multiply(v).mod(P);
        BigInteger v7 = v3.multiply(v3).mod(P).multiply(v).mod(P);
        BigInteger x = u.multiply(v3).mod(P)
                .multiply(u.multiply(v7).mod(P).modPow(EXP_P5_8, P)).mod(P);
        BigInteger vx2 = v.multiply(x).mod(P).multiply(x).mod(P);
        if (!vx2.equals(u)) {
            BigInteger negU = P.subtract(u).mod(P);
            if (vx2.equals(negU)) {
                x = x.multiply(SQRT_M1).mod(P);
            } else {
                return null;
            }
        }
        if (x.signum() == 0 && sign == 1) return null;
        if (x.testBit(0) != (sign == 1)) x = P.subtract(x).mod(P);
        return x;
    }

    private static Point decodePoint(byte[] enc) {
        if (enc == null || enc.length != 32) return null;
        byte[] copy = Arrays.copyOf(enc, 32);
        int sign = (copy[31] & 0x80) >>> 7;
        copy[31] &= 0x7F;
        BigInteger y = decodeLittleEndian(copy, 0, 32);
        BigInteger x = recoverX(y, sign);
        if (x == null) return null;
        return new Point(x, y, BigInteger.ONE, x.multiply(y).mod(P));
    }

    private static Point add(Point p1, Point p2) {
        BigInteger a = p1.y.subtract(p1.x).multiply(p2.y.subtract(p2.x)).mod(P);
        BigInteger b = p1.y.add(p1.x).multiply(p2.y.add(p2.x)).mod(P);
        BigInteger c = p1.t.multiply(D2).mod(P).multiply(p2.t).mod(P);
        BigInteger d = p1.z.multiply(p2.z).shiftLeft(1).mod(P);
        BigInteger e = b.subtract(a).mod(P);
        BigInteger f = d.subtract(c).mod(P);
        BigInteger g = d.add(c).mod(P);
        BigInteger h = b.add(a).mod(P);
        return new Point(
                e.multiply(f).mod(P),
                g.multiply(h).mod(P),
                f.multiply(g).mod(P),
                e.multiply(h).mod(P)
        );
    }

    private static Point scalarMul(Point base, BigInteger scalar) {
        Point r = IDENTITY;
        Point q = base;
        int bits = scalar.bitLength();
        for (int i = 0; i < bits; i++) {
            if (scalar.testBit(i)) r = add(r, q);
            q = add(q, q);
        }
        return r;
    }

    private static boolean equalPoints(Point p1, Point p2) {
        BigInteger x1z2 = p1.x.multiply(p2.z).mod(P);
        BigInteger x2z1 = p2.x.multiply(p1.z).mod(P);
        if (!x1z2.equals(x2z1)) return false;
        BigInteger y1z2 = p1.y.multiply(p2.z).mod(P);
        BigInteger y2z1 = p2.y.multiply(p1.z).mod(P);
        return y1z2.equals(y2z1);
    }

    public static boolean verify(byte[] publicKey32, byte[] message, byte[] signature64) {
        if (publicKey32 == null || publicKey32.length != 32) return false;
        if (signature64 == null || signature64.length != 64) return false;
        if (message == null) return false;
        try {
            byte[] rBytes = Arrays.copyOfRange(signature64, 0, 32);
            BigInteger s = decodeLittleEndian(signature64, 32, 32);
            if (s.compareTo(L) >= 0) return false; // RFC 8032 canonical S check

            Point aPoint = decodePoint(publicKey32);
            Point rPoint = decodePoint(rBytes);
            if (aPoint == null || rPoint == null) return false;

            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            sha512.update(rBytes);
            sha512.update(publicKey32);
            sha512.update(message);
            byte[] digest = sha512.digest();
            BigInteger k = decodeLittleEndian(digest, 0, 64).mod(L);

            Point lhs = scalarMul(BASE, s);
            Point rhs = add(rPoint, scalarMul(aPoint, k));
            return equalPoints(lhs, rhs);
        } catch (Exception e) {
            return false;
        }
    }
}
