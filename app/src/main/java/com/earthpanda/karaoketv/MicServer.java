package com.earthpanda.karaoketv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.security.KeyPairGenerator;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocketFactory;

import fi.iki.elonen.NanoHTTPD;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Serves one local page and authenticated signaling. Media goes directly over WebRTC. */
final class MicServer extends NanoHTTPD {
    static final String REMOVED = "removed";
    interface Signaling {
        String handle(String path, String client, String address, String body) throws Exception;
    }

    static LinkAddress localAddress(Context context) throws IOException {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        Network network = manager.getActiveNetwork();
        NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        LinkProperties links = manager.getLinkProperties(network);
        if (links != null && caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
            for (LinkAddress link : links.getLinkAddresses()) {
                if (link.getAddress() instanceof Inet4Address && link.getAddress().isSiteLocalAddress()) return link;
            }
        }
        throw new IOException("请先连接家庭 Wi-Fi 或有线网络");
    }

    private final LinkAddress link;
    private final String token;
    private final String page;
    private final Signaling signaling;
    private final Supplier<MicTuning> tuning;
    private final java.security.cert.X509Certificate certificate;

    static final class ConnectionInfo {
        final String origin, sha256, sha1;

        private ConnectionInfo(String origin, java.security.cert.X509Certificate certificate) throws Exception {
            this.origin = origin;
            sha256 = MicCertificate.fingerprint(certificate, "SHA-256");
            sha1 = MicCertificate.fingerprint(certificate, "SHA-1");
        }
    }

    ConnectionInfo connectionInfo() throws Exception {
        return new ConnectionInfo(origin(), certificate);
    }

    MicServer(Context context, LinkAddress address, int port, Signaling signaling, Supplier<MicTuning> tuning) throws Exception {
        super(address.getAddress().getHostAddress(), port);
        this.link = address;
        this.signaling = signaling;
        this.tuning = tuning;
        byte[] key = new byte[24];
        new SecureRandom().nextBytes(key);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
        try (InputStream in = context.getResources().openRawResource(R.raw.phone_mic);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
            page = bytes.toString("UTF-8");
        }
        KeyStore keys = localKeys(getHostname());
        certificate = (java.security.cert.X509Certificate) keys.getCertificate(ALIAS);
        makeSecure(localTls(keys), null);
        setAsyncRunner(new LimitedClients());
    }

    void open() throws IOException {
        start(6000, true);
    }

    private String origin() { return "https://" + getHostname() + ":" + getListeningPort(); }
    String pairingUrl() { return origin() + "/#" + token; }

    private Response html(String content) {
        content = content.replace("data-defaults=\"\"", "data-defaults=\"" + tuning.get().encode() + "\"");
        Response r = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", content);
        r.addHeader("Cache-Control", "no-store");
        r.addHeader("Referrer-Policy", "no-referrer");
        r.addHeader("Content-Security-Policy", "default-src 'none'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'");
        return r;
    }

    private static final String ALIAS = "phone-mic-local";

    private static synchronized KeyStore localKeys(String host) throws Exception {
        final String alias = ALIAS;
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        // Android's TLS provider passes the already hashed handshake to the signing key.
        KeyFactory ec = KeyFactory.getInstance("EC", "AndroidKeyStore");
        if (!keys.containsAlias(alias) || !Arrays.asList(ec.getKeySpec(keys.getKey(alias, null),
                KeyInfo.class).getDigests()).contains(KeyProperties.DIGEST_NONE)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                    .build());
            generator.generateKeyPair();
        }
        java.security.cert.X509Certificate current = (java.security.cert.X509Certificate) keys.getCertificate(alias);
        if (!MicCertificate.matches(current, host)) {
            java.security.PrivateKey key = (java.security.PrivateKey) keys.getKey(alias, null);
            java.security.cert.X509Certificate cert = MicCertificate.issue(key, current.getPublicKey(), host);
            keys.setKeyEntry(alias, key, null, new java.security.cert.Certificate[]{cert});
        }
        return keys;
    }

    private static SSLServerSocketFactory localTls(KeyStore keys) throws Exception {
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, null);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(km.getKeyManagers(), null, null);
        return tls.getServerSocketFactory();
    }

    private boolean onLink(String address) throws IOException {
        byte[] remote = InetAddress.getByName(address).getAddress();
        byte[] local = link.getAddress().getAddress();
        if (remote.length != local.length) return false;
        for (int i = 0; i < link.getPrefixLength(); i++) {
            if (((remote[i / 8] ^ local[i / 8]) & (128 >> (i % 8))) != 0) return false;
        }
        return true;
    }

    @Override public Response serve(IHTTPSession req) {
        Map<String, String> h = req.getHeaders();
        try {
            String secure = getHostname() + ":" + getListeningPort();
            if (!secure.equals(h.get("host")) || !onLink(req.getRemoteIpAddress()))
                return reply(Response.Status.FORBIDDEN, "请连接同一局域网");
            if (req.getMethod() == Method.GET && "/".equals(req.getUri())) {
                return html(page);
            }
            if (req.getMethod() != Method.POST || !token.equals(h.get("x-mic-key"))
                    || !("https://" + secure).equals(h.get("origin"))) {
                return reply(Response.Status.FORBIDDEN, "二维码已失效，请重新扫码");
            }
            String client = h.get("x-mic-client");
            int length = Integer.parseInt(h.getOrDefault("content-length", "0"));
            if (client == null || !client.matches("[0-9a-f]{32}") || length < 0 || length > 16384
                    || h.containsKey("transfer-encoding")) return reply(Response.Status.BAD_REQUEST, "请求无效");
            byte[] bytes = new byte[length];
            new DataInputStream(req.getInputStream()).readFully(bytes);
            String result = signaling.handle(req.getUri(), client, req.getRemoteIpAddress(), new String(bytes, UTF_8));
            if (REMOVED.equals(result)) return reply(Response.Status.FORBIDDEN, REMOVED);
            return reply(result == null ? Response.Status.CONFLICT : Response.Status.OK,
                    result == null ? "麦克风已满或连接已结束，请稍后重试" : result);
        } catch (Exception e) {
            return reply(Response.Status.BAD_REQUEST, "连接失败，请重试");
        }
    }

    private Response reply(Response.Status status, String body) {
        Response r = newFixedLengthResponse(status, "text/plain; charset=utf-8", body);
        r.addHeader("Cache-Control", "no-store");
        if (status != Response.Status.OK) r.closeConnection(true);
        return r;
    }

    private static final class LimitedClients implements AsyncRunner {
        private final Set<ClientHandler> clients = ConcurrentHashMap.newKeySet();
        @Override public void exec(ClientHandler handler) {
            if (clients.size() >= 16) { handler.close(); return; }
            clients.add(handler);
            new Thread(handler, "Mic HTTPS").start();
        }
        @Override public void closed(ClientHandler handler) { clients.remove(handler); }
        @Override public void closeAll() { for (ClientHandler handler : clients) handler.close(); }
    }
}
