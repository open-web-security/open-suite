package osertsuite.decoder;

import java.util.List;

/** The signature algorithms of JSON Web Tokens that the Decoder signs and checks: HMAC, RSA PKCS#1 and ECDSA, each with SHA-2 of 256, 384 or 512 bits. */
enum JwtAlgorithm {
    HS256("HmacSHA256", 0), HS384("HmacSHA384", 0), HS512("HmacSHA512", 0),
    RS256("SHA256withRSA", 0), RS384("SHA384withRSA", 0), RS512("SHA512withRSA", 0),
    ES256("SHA256withECDSAinP1363Format", 256), ES384("SHA384withECDSAinP1363Format", 384), ES512("SHA512withECDSAinP1363Format", 521);

    /** The name for the Java security provider. */
    final String jca;
    /** For ECDSA, the size in bits of the curve the algorithm needs; 0 for the others. */
    final int curveBits;

    JwtAlgorithm(String jca, int curveBits) {
        this.jca = jca;
        this.curveBits = curveBits;
    }

    boolean hmac() { return name().startsWith("HS"); }

    /** The algorithm with this name (as in a token's header, case matters), or null; "none" is not one. */
    static JwtAlgorithm of(String name) {
        for (JwtAlgorithm a : values()) if (a.name().equals(name)) return a;
        return null;
    }

    static List<String> names() { return java.util.Arrays.stream(values()).map(Enum::name).toList(); }
}
