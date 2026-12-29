package com.earthpanda.karaoketv;

import org.junit.Test;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class MicPairingTest {
    private static final String ID = "1234567890abcdef1234567890abcdef";
    private final MicPairing pairing;
    private final String[] qr;

    public MicPairingTest() throws Exception {
        pairing = new MicPairing();
        qr = pairing.fragment().split("\\.");
    }

    private Cipher cipher(int mode, byte[] iv, String direction) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(Base64.getUrlDecoder().decode(qr[2]), "AES"),
                new GCMParameterSpec(128, iv));
        c.updateAAD(("v1." + qr[1] + "." + ID + "." + direction).getBytes(UTF_8));
        return c;
    }

    private String packet(String action) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        byte[] data = cipher(Cipher.ENCRYPT_MODE, iv, "request").doFinal((action + "\n" + ID + "\n").getBytes(UTF_8));
        return ID + "\n" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(12 + data.length).put(iv).put(data).array());
    }

    private String contents(String reply) throws Exception {
        assertTrue(reply.startsWith(ID + "\n"));
        byte[] blob = Base64.getUrlDecoder().decode(reply.substring(33));
        byte[] iv = new byte[12];
        ByteBuffer.wrap(blob).get(iv);
        return new String(cipher(Cipher.DECRYPT_MODE, iv, "response").doFinal(blob,12,blob.length - 12), UTF_8);
    }

    @Test public void receiverCredentialIsSeparateFromPhoneAndRoomChangesEverySession() throws Exception {
        assertEquals("#v1",qr[0]);
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(pairing.owner.getBytes(UTF_8))), qr[1]);
        assertFalse(pairing.fragment().contains(pairing.owner));
        assertNotEquals(pairing.fragment(),new MicPairing().fragment());
    }

    @Test public void setupRoundTripAndDuplicateRejection() throws Exception {
        String data = packet("ready");
        String result = pairing.answer(data, (action, client, body) -> {
            assertEquals("/ready",action);
            assertEquals(ID,client);
            return "100:35:20:1";
        });
        assertEquals("200\n100:35:20:1",contents(result));
        assertThrows(IllegalArgumentException.class, () -> pairing.answer(data,null));
    }

    @Test public void rejectWrongSessionAndControlTraffic() throws Exception {
        String data = packet("ready");
        assertThrows(GeneralSecurityException.class, () -> new MicPairing().answer(data,null));
        assertEquals("400\n",contents(pairing.answer(packet("mix"), (action,id,body) -> {
            fail("mix must use local channel");
            return null;
        })));
    }
}
