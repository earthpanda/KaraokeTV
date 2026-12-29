package com.earthpanda.karaoketv;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One foreground TV session. Only the TV has the mailbox credential. The separate
 * pairing key is in the QR fragment, never in a request to the signaling service. */
final class MicPairing {
    interface Receiver {
        String request(String path, String client, String body) throws Exception;
    }

    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Set<String> seen = new LinkedHashSet<>();
    private final byte[] key = random(32);
    final String owner = url(random(32));
    final String room;

    MicPairing() throws GeneralSecurityException {
        room = url(MessageDigest.getInstance("SHA-256").digest(owner.getBytes(UTF_8)));
    }

    String fragment() { return "#v1." + room + "." + url(key); }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String url(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private Cipher cipher(int mode, byte[] iv, String id, String direction) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(("v1." + room + "." + id + "." + direction).getBytes(UTF_8));
        return cipher;
    }

    // Invoked serially by the poller. Only connection establishment goes through this mailbox.
    String answer(String envelope, Receiver receiver) throws GeneralSecurityException {
        if (envelope.length() > 24576 || envelope.indexOf('\n') != 32) throw new IllegalArgumentException();
        String id = envelope.substring(0, 32);
        if (!ID.matcher(id).matches() || seen.contains(id)) throw new IllegalArgumentException();
        byte[] data = Base64.getUrlDecoder().decode(envelope.substring(33));
        if (data.length < 28) throw new IllegalArgumentException();
        byte[] iv = new byte[12];
        ByteBuffer.wrap(data).get(iv);
        byte[] clear = cipher(Cipher.DECRYPT_MODE, iv, id, "request").doFinal(data, 12, data.length-12);
        seen.add(id);
        if (seen.size() > 512) seen.remove(seen.iterator().next());
        String[] parts = new String(clear, UTF_8).split("\n", 3);
        String reply;
        if (parts.length != 3 || !ID.matcher(parts[1]).matches() || clear.length > 16448
                || !("songs".equals(parts[0]) || "ready".equals(parts[0]) || "join".equals(parts[0]) || "rejoin".equals(parts[0]))) {
            reply = "400\n";
        } else {
            try {
                String text = receiver.request("/" + parts[0], parts[1], parts[2]);
                reply = text == null ? "409\n" : "removed".equals(text) ? "403\nremoved" : "200\n" + text;
            } catch (Exception e) {
                reply = "400\n";
            }
        }
        byte[] nonce = random(12);
        byte[] payload = cipher(Cipher.ENCRYPT_MODE, nonce, id, "response").doFinal(reply.getBytes(UTF_8));
        return id + "\n" + url(ByteBuffer.allocate(nonce.length + payload.length).put(nonce).put(payload).array());
    }
}
