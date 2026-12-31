package osertsuite.decoder;

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.openssl.PEMEncryptedKeyPair;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo;

import java.io.IOException;
import java.io.StringReader;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.ECKey;

/** Reads the keys of a JWT from PEM text: a private key to sign with, or a public key or certificate to check with. */
final class JwtKeys {
    private JwtKeys() {}

    /** The longest PEM text read; a key is a few kilobytes. */
    static final int MAX_PEM_CHARS = 100_000;

    static PrivateKey privateKey(String pem, JwtAlgorithm algorithm) throws Transforms.Failure {
        PrivateKey key = privateKey(pem);
        checkKind(key.getAlgorithm(), key instanceof ECKey ec ? ec.getParams().getOrder().bitLength() : 0, algorithm);
        return key;
    }

    static PublicKey publicKey(String pem, JwtAlgorithm algorithm) throws Transforms.Failure {
        PublicKey key = publicKey(pem);
        checkKind(key.getAlgorithm(), key instanceof ECKey ec ? ec.getParams().getOrder().bitLength() : 0, algorithm);
        return key;
    }

    /** A private key of any kind, from PEM text (PKCS#8, or PKCS#1 and SEC1 key pairs); a key that needs a password is refused. */
    static PrivateKey privateKey(String pem) throws Transforms.Failure {
        Object found = read(pem);
        JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
        try {
            PrivateKey key;
            if (found instanceof PEMKeyPair pair) key = converter.getKeyPair(pair).getPrivate();
            else if (found instanceof PrivateKeyInfo info) key = converter.getPrivateKey(info);
            else if (found instanceof PEMEncryptedKeyPair || found instanceof PKCS8EncryptedPrivateKeyInfo)
                throw new Transforms.Failure("the private key is encrypted with a password: decrypt it first");
            else throw new Transforms.Failure("this is not a private key in PEM form (BEGIN PRIVATE KEY, BEGIN RSA PRIVATE KEY or BEGIN EC PRIVATE KEY)");
            return key;
        } catch (IOException | RuntimeException e) {
            throw new Transforms.Failure("the private key could not be read: " + e.getMessage());
        }
    }

    /** A public key of any kind, from a public key, a certificate or a key pair in PEM text. */
    static PublicKey publicKey(String pem) throws Transforms.Failure {
        Object found = read(pem);
        JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
        try {
            PublicKey key;
            if (found instanceof SubjectPublicKeyInfo info) key = converter.getPublicKey(info);
            else if (found instanceof X509CertificateHolder cert) key = converter.getPublicKey(cert.getSubjectPublicKeyInfo());
            else if (found instanceof PEMKeyPair pair) key = converter.getKeyPair(pair).getPublic();
            else throw new Transforms.Failure("this is not a public key or certificate in PEM form (BEGIN PUBLIC KEY or BEGIN CERTIFICATE)");
            return key;
        } catch (IOException | RuntimeException e) {
            throw new Transforms.Failure("the public key could not be read: " + e.getMessage());
        }
    }

    private static Object read(String pem) throws Transforms.Failure {
        if (pem == null || pem.isBlank()) throw new Transforms.Failure("enter the key, in PEM form");
        if (pem.length() > MAX_PEM_CHARS) throw new Transforms.Failure("the key is too long to be a key");
        try (PEMParser parser = new PEMParser(new StringReader(pem.strip()))) {
            Object o = parser.readObject();
            if (o == null) throw new Transforms.Failure("no PEM key was found: it starts with a line like -----BEGIN PRIVATE KEY-----");
            return o;
        } catch (IOException | RuntimeException e) {
            throw new Transforms.Failure("the key could not be read as PEM: " + e.getMessage());
        }
    }

    /** The key must be of the kind the algorithm uses: RSA for RS, an EC key on the algorithm's curve for ES. */
    private static void checkKind(String keyAlgorithm, int curveBits, JwtAlgorithm a) throws Transforms.Failure {
        boolean ec = a.curveBits > 0;
        if (ec ? !keyAlgorithm.startsWith("EC") : !keyAlgorithm.equals("RSA"))
            throw new Transforms.Failure(a + " needs " + (ec ? "an EC" : "an RSA") + " key; this is a " + keyAlgorithm + " key");
        if (ec && curveBits != a.curveBits)
            throw new Transforms.Failure(a + " needs a P-" + a.curveBits + " key; this one is P-" + curveBits);
    }
}
