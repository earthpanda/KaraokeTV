package com.earthpanda.karaoketv;

import org.junit.Test;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class MicCertificateTest {
    @Test public void localCertificateIdentifiesOnlyCurrentAddress() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = generator.generateKeyPair();
        X509Certificate cert = MicCertificate.issue(pair.getPrivate(), pair.getPublic(), "192.0.2.5");
        cert.verify(pair.getPublic());
        cert.checkValidity();
        assertTrue(MicCertificate.fingerprint(cert, "SHA-256").matches("[A-F0-9]{2}(:[A-F0-9]{2}){31}"));
        assertTrue(MicCertificate.fingerprint(cert, "SHA-1").matches("[A-F0-9]{2}(:[A-F0-9]{2}){19}"));
        assertTrue(MicCertificate.matches(cert, "192.0.2.5"));
        assertFalse(MicCertificate.matches(cert, "192.0.2.6"));
        assertTrue(cert.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.1"));
        assertEquals(-1, cert.getBasicConstraints());
        assertTrue(cert.getNotAfter().getTime() - cert.getNotBefore().getTime() <= TimeUnit.DAYS.toMillis(180));
    }
}
