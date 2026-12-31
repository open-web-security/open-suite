package osertsuite.decoder;

import osertsuite.core.Json;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Signs the data, taken as the claims of a token, and gives the whole token: header, claims and signature. */
final class JwtSignOp implements CryptoOp {

    @Override public String label() { return " JWT sign"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.choice("algorithm", "Algorithm", JwtAlgorithm.names().toArray(new String[0])),
                Setting.multiline("key", "Secret (HS), or private key in PEM form (RS, ES)"),
                Setting.choice("keyFormat", "Secret is written as (HS only)", CryptoOps.KEY_FORMATS),
                Setting.text("typ", "Header typ (blank to leave it out)", "JWT"),
                Setting.text("kid", "Header kid (blank to leave it out)", ""));
    }

    @Override public byte[] run(byte[] claims, Map<String, String> v) throws Transforms.Failure {
        JwtAlgorithm a = JwtAlgorithm.of(CryptoOps.get(v, "algorithm"));
        if (a == null) throw new Transforms.Failure("choose an algorithm");
        if (claims.length == 0) throw new Transforms.Failure("there are no claims to sign: the data is empty");
        StringBuilder header = new StringBuilder("{\"alg\":\"" + a + "\"");
        String typ = CryptoOps.get(v, "typ").strip(), kid = CryptoOps.get(v, "kid").strip();
        if (!typ.isEmpty()) header.append(",\"typ\":").append(Json.quote(typ));
        if (!kid.isEmpty()) header.append(",\"kid\":").append(Json.quote(kid));
        header.append('}');
        String signingInput = Jwt.b64(header.toString().getBytes(StandardCharsets.UTF_8)) + "." + Jwt.b64(claims);
        String key = CryptoOps.get(v, "key");
        byte[] signature = a.hmac()
                ? Jwt.signHmac(a, CryptoOps.bytes(key, CryptoOps.get(v, "keyFormat"), "secret"), signingInput)
                : Jwt.signAsymmetric(a, JwtKeys.privateKey(key, a), signingInput);
        return (signingInput + "." + Jwt.b64(signature)).getBytes(StandardCharsets.US_ASCII);
    }
}
