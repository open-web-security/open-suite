package osertsuite.decoder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the signature of a token and, if it is right, gives its claims. The algorithm is the token's own, as long as it is one of
 * {@link JwtAlgorithm}; a token that is unsigned ("none") or signed another way is refused, never passed.
 */
final class JwtVerifyOp implements CryptoOp {

    private static final Pattern ALG = Pattern.compile("\"alg\"\\s*:\\s*\"([^\"]*)\"");

    @Override public String label() { return " JWT verify"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.multiline("key", "Secret (HS), or public key or certificate in PEM form (RS, ES)"),
                Setting.choice("keyFormat", "Secret is written as (HS only)", CryptoOps.KEY_FORMATS));
    }

    @Override public byte[] run(byte[] token, Map<String, String> v) throws Transforms.Failure {
        String[] parts = new String(token, StandardCharsets.ISO_8859_1).strip().split("\\.", -1);
        if (parts.length != 3) throw new Transforms.Failure("a token is three parts separated by dots; this has " + parts.length);
        byte[] header = Jwt.unb64(parts[0]), claims = Jwt.unb64(parts[1]), signature = Jwt.unb64(parts[2]);
        if (header == null || claims == null || signature == null) throw new Transforms.Failure("a part of the token is not Base64URL");
        Matcher m = ALG.matcher(new String(header, StandardCharsets.UTF_8));
        if (!m.find()) throw new Transforms.Failure("the token's header names no algorithm");
        JwtAlgorithm a = JwtAlgorithm.of(m.group(1));
        if (a == null) throw new Transforms.Failure("the token says it is signed with \"" + m.group(1) + "\", which is not checked here: it is unsigned, or uses an algorithm this does not have");
        String signingInput = parts[0] + "." + parts[1];
        String key = CryptoOps.get(v, "key");
        boolean good;
        if (a.hmac()) {
            if (key.stripLeading().startsWith("-----BEGIN"))
                throw new Transforms.Failure("the token is signed with " + a + ", a shared secret, and the key given is a PEM key: a public key is not a secret, and"
                        + " treating it as one is how a token is forged. Enter the secret.");
            good = Jwt.same(signature, Jwt.signHmac(a, CryptoOps.bytes(key, CryptoOps.get(v, "keyFormat"), "secret"), signingInput));
        } else {
            good = Jwt.checkAsymmetric(a, JwtKeys.publicKey(key, a), signingInput, signature);
        }
        if (!good) throw new Transforms.Failure("the signature does not match: the key is wrong, or the token was changed");
        return claims;
    }
}
