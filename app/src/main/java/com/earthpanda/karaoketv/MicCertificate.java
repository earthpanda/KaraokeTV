package com.earthpanda.karaoketv;

import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import javax.security.auth.x500.X500Principal;

/** A local identity for the receiver's current address. Trust is decided by the browser. */
final class MicCertificate {
    private static final long DAY = TimeUnit.DAYS.toMillis(1);
    private static final X500Principal NAME = new X500Principal("CN=Local Microphone");

    // Display only. Some mobile certificate viewers show just the legacy fingerprint.
    static String fingerprint(X509Certificate cert, String algorithm) throws Exception {
        byte[] bytes = MessageDigest.getInstance(algorithm).digest(cert.getEncoded());
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) {
            if (result.length() > 0) result.append(':');
            result.append(String.format(Locale.ROOT, "%02X", b & 0xff));
        }
        return result.toString();
    }

    static boolean matches(X509Certificate cert, String address) throws Exception {
        long now = System.currentTimeMillis();
        if (cert.getNotBefore().getTime() > now || cert.getNotAfter().getTime() < now + DAY
                || cert.getExtendedKeyUsage() == null
                || !cert.getExtendedKeyUsage().contains(KeyPurposeId.id_kp_serverAuth.getId())
                || cert.getSubjectAlternativeNames() == null) return false;
        for (List<?> entry : cert.getSubjectAlternativeNames()) {
            if (Integer.valueOf(GeneralName.iPAddress).equals(entry.get(0)) && address.equals(entry.get(1))) return true;
        }
        return false;
    }

    static X509Certificate issue(PrivateKey key, PublicKey pub, String address) throws Exception {
        long now = System.currentTimeMillis();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(NAME,
                new BigInteger(128, new SecureRandom()).add(BigInteger.ONE),
                new Date(now - DAY), new Date(now + 179 * DAY), NAME, pub);
        builder.addExtension(Extension.subjectAlternativeName, false,
                new GeneralNames(new GeneralName(GeneralName.iPAddress, address)));
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
        builder.addExtension(Extension.extendedKeyUsage, false, new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        byte[] encoded = builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(key)).getEncoded();
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
    }
}
