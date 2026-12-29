package com.earthpanda.karaoketv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.util.function.Consumer;
import javax.net.ssl.HttpsURLConnection;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The TV only makes outbound HTTPS requests. A stalled mailbox must not block audio or the UI. */
final class MicRelay implements AutoCloseable {
    private final String origin;
    private final MicPairing pairing;
    private final MicPairing.Receiver receiver;
    private final Consumer<Boolean> status;
    private final Thread thread = new Thread(this::run, "Mic pairing");
    private volatile HttpsURLConnection active;
    private volatile boolean closed;

    MicRelay(String origin, MicPairing.Receiver receiver, Consumer<Boolean> status) throws GeneralSecurityException {
        this.origin = origin;
        this.receiver = receiver;
        this.status = status;
        pairing = new MicPairing();
    }

    String pairingUrl() { return origin + "/" + pairing.fragment(); }
    void start() { thread.start(); }

    @Override public void close() {
        closed = true;
        thread.interrupt();
        HttpsURLConnection current = active;
        if (current != null) current.disconnect();
    }

    private void run() {
        try {
            listen();
        } finally {
            // Best effort on the network thread. A lost receiver also expires server-side.
            Thread.interrupted();
            try { post("close", ""); } catch (IOException | RuntimeException ignored) {}
        }
    }

    private void listen() {
        int retry = 1;
        while (!closed) {
            try {
                if (!"ok".equals(post("open", ""))) throw new IOException();
                status.accept(true);
                retry = 1;
                while (!closed) {
                    String message = post("listen", "");
                    if (message.isEmpty()) continue;
                    try {
                        String reply = pairing.answer(message, receiver);
                        if (!closed) post("answer", reply);
                    } catch (GeneralSecurityException | IllegalArgumentException invalid) {
                        // Never deliver unauthenticated messages to the receiver.
                    }
                }
            } catch (IOException | RuntimeException offline) {
                if (closed) return;
                status.accept(false);
                try { Thread.sleep(1000L * retry); } catch (InterruptedException done) { return; }
                retry = Math.min(16, 2 * retry);
            }
        }
    }

    private String post(String operation, String content) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) new URL(origin + "/v1/" + operation).openConnection();
        active = c;
        try {
            if (closed && !"close".equals(operation)) throw new IOException();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout("close".equals(operation) ? 2000 : 5000);
            c.setReadTimeout("listen".equals(operation) ? 26000 : "close".equals(operation) ? 2000 : 6000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Authorization", "Bearer " + pairing.owner);
            c.setRequestProperty("Content-Type", "text/plain");
            c.setDoOutput(true);
            byte[] data = content.getBytes(UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) { out.write(data); }
            int code = c.getResponseCode();
            if (code == 410 && "answer".equals(operation)) return "";
            if (code != 200) throw new IOException();
            try (InputStream input = c.getInputStream(); ByteArrayOutputStream result = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (result.size() + n > 24576) throw new IOException();
                    result.write(buffer, 0, n);
                }
                return result.toString("UTF-8");
            }
        } finally {
            active = null;
            c.disconnect();
        }
    }
}
