// Writes core/src/commonTest/.../JavaCases.kt: what Java itself gives for String.format, BigDecimal and BigInteger,
// so the shared stand-ins (Fmt.kt, HexBits.kt) are checked against it on Android and on Kotlin/Native alike.
// usage: java tools/JavaCases.java > core/src/commonTest/kotlin/dev/skye/orcahandy/core/JavaCases.kt

import java.math.*;
import java.util.*;

public class JavaCases {
    static StringBuilder out = new StringBuilder();
    static List<String> chunk(List<String> lines) {
        List<String> chunks = new ArrayList<>(); StringBuilder c = new StringBuilder();
        for (String l : lines) { if (c.length() + l.length() > 50000) { chunks.add(c.toString()); c.setLength(0); } c.append(l).append('\n'); }
        if (c.length() > 0) chunks.add(c.toString());
        return chunks;
    }
    static void emit(String name, List<String> lines) {
        List<String> chunks = chunk(lines);
        for (int i = 0; i < chunks.size(); i++) {
            out.append("private const val ").append(name).append(i).append(" = \"\"\"\n").append(chunks.get(i)).append("\"\"\"\n\n");
        }
        out.append("internal val ").append(name).append(": List<String> = listOf(");
        for (int i = 0; i < chunks.size(); i++) out.append(i > 0 ? ", " : "").append(name).append(i);
        out.append(").flatMap { it.lines() }.filter { it.isNotEmpty() }\n\n");
    }
    public static void main(String[] a) {
        Random r = new Random(20261212);
        List<Double> numbers = new ArrayList<>(List.of(0.0, -0.0, 0.05, 0.15, 0.25, 0.35, 0.45, 2.675, 1.005, 1.0E-5, 1.5E-7, 9.995, 99.95, 999.5, 0.5, 1.5, 2.5, -2.5, -0.05, 1.0E7, 1.23456789E8, 1.0E21, 1.0E-10, 4.35, 0.125, 0.375, 1234567.891, 3.0E-4, 0.0049999, 0.00049, 7.0E-4, 123.456, Double.MIN_VALUE, Double.MAX_VALUE, 2.0E-3));
        for (int i = 0; i < 1600; i++) {
            double x;
            switch (i % 5) {
                case 0 -> x = r.nextDouble() * 10;
                case 1 -> x = r.nextDouble() * 1000 - 500;
                case 2 -> x = Math.round(r.nextDouble() * 100000) / 1000.0 + 0.0005;
                case 3 -> x = r.nextGaussian() * Math.pow(10, r.nextInt(16) - 8);
                default -> x = Math.round(r.nextDouble() * 2000) / 20.0;
            }
            numbers.add(x);
        }
        List<String> fixed = new ArrayList<>();
        for (int i = 0; i < numbers.size(); i++) {
            double x = numbers.get(i);
            int d = i % 7;
            fixed.add(Long.toHexString(Double.doubleToRawLongBits(x)) + " " + d + " " + String.format(Locale.ROOT, "%." + d + "f", x));
        }
        for (int i = 0; i < 300; i++) {
            float f = (float) (r.nextGaussian() * Math.pow(10, r.nextInt(8) - 3));
            int d = i % 4;
            fixed.add("f" + Integer.toHexString(Float.floatToRawIntBits(f)) + " " + d + " " + String.format(Locale.ROOT, "%." + d + "f", f));
        }
        emit("FIXED_CASES", fixed);
        List<String> plain = new ArrayList<>();
        for (int i = 0; i < 1200; i++) {
            double x = switch (i % 4) {
                case 0 -> (float) (r.nextGaussian() * 300);
                case 1 -> r.nextDouble() * 256 - 128;
                case 2 -> r.nextGaussian() * Math.pow(10, r.nextInt(12) - 6);
                default -> Math.round(r.nextDouble() * 1e6) / 1e6;
            };
            int scale = (i % 3 == 0) ? 6 : (i % 3 == 1 ? 3 : 9);
            plain.add(Long.toHexString(Double.doubleToRawLongBits(x)) + " " + scale + " " + new BigDecimal(x).setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
        }
        emit("PLAIN_CASES", plain);
        List<String> pad = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            long v = switch (i % 4) { case 0 -> r.nextInt(100); case 1 -> r.nextInt(); case 2 -> r.nextLong(); default -> -r.nextInt(1000); };
            int w = 1 + i % 10;
            String hexL = String.format(Locale.ROOT, "%0" + w + "x", v), hexU = String.format(Locale.ROOT, "%0" + w + "X", v);
            String dec = String.format(Locale.ROOT, "%0" + w + "d", v);
            pad.add(v + " " + w + " " + dec + " " + hexL + " " + hexU);
            int iv = (int) v;
            pad.add("i" + iv + " " + w + " " + String.format(Locale.ROOT, "%0" + w + "d", iv) + " " + String.format(Locale.ROOT, "%0" + w + "x", iv) + " " + String.format(Locale.ROOT, "%0" + w + "X", iv));
        }
        emit("PAD_CASES", pad);
        List<String> bits = new ArrayList<>();
        String alphabet = "0123456789abcdefABCDEF";
        List<String> texts = new ArrayList<>(List.of("3EC1AFFF9CFF", "0", "00000000", "1", "FFFFFFFF", "ffff", "8000000000000000", "-1", "-0", "+F", "-7F", "-80", "", "-", "+", "xyz", "1 2", "0x1F", "deadBEEF"));
        for (int i = 0; i < 600; i++) {
            StringBuilder s = new StringBuilder(new String[]{"", "-", "+"}[r.nextInt(3)]);
            int n = 1 + r.nextInt(30);
            for (int j = 0; j < n; j++) s.append(alphabet.charAt(r.nextInt(22)));
            texts.add(s.toString());
        }
        for (String t : texts) {
            String result;
            try {
                BigInteger b = new BigInteger(t, 16);
                StringBuilder set = new StringBuilder();
                for (int n = 0; n < 140; n++) set.append(b.testBit(n) ? '1' : '0');
                result = b.intValue() + " " + set;
            } catch (NumberFormatException e) { result = "invalid"; }
            bits.add("[" + t + "] " + result);
        }
        emit("BITS_CASES", bits);
        List<String> digests = new ArrayList<>();
        try {
            for (int size : new int[]{0, 1, 3, 55, 56, 57, 63, 64, 65, 119, 120, 127, 128, 200, 1000}) {
                byte[] bytes = new byte[size];
                r.nextBytes(bytes);
                digests.add(HexFormat.of().formatHex(bytes) + " " + HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest(bytes))
                    + " " + HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
            }
        } catch (java.security.NoSuchAlgorithmException e) { throw new RuntimeException(e); }
        emit("DIGEST_CASES", digests);
        System.out.print("// Made by Java " + System.getProperty("java.version") + " (String.format, BigDecimal, BigInteger), 12 Dec 2026.\n// Regenerate with tools/JavaCases.java; do not edit by hand.\n\npackage dev.skye.orcahandy.core\n\n" + out);
    }
}
