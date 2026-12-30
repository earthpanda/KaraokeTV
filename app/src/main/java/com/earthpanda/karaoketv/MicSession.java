package com.earthpanda.karaoketv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.net.LinkAddress;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import livekit.org.webrtc.AudioTrack;
import livekit.org.webrtc.AudioTrackSink;
import livekit.org.webrtc.DataChannel;
import livekit.org.webrtc.IceCandidate;
import livekit.org.webrtc.MediaConstraints;
import livekit.org.webrtc.MediaStream;
import livekit.org.webrtc.PeerConnection;
import livekit.org.webrtc.PeerConnectionFactory;
import livekit.org.webrtc.RtpReceiver;
import livekit.org.webrtc.SdpObserver;
import livekit.org.webrtc.SessionDescription;
import livekit.org.webrtc.audio.JavaAudioDeviceModule;

/** One foreground session. Native peer calls and teardown are serialized off the UI thread. */
final class MicSession {
    interface Listener {
        void changed(MicSession source, Bitmap code, String state, MicRoster.Seat[] seats, int mvVolume);
    }

    private final Context context;
    private final Listener listener;
    private final PhoneSongs songs;
    private final Map<String, Call> guests = new LinkedHashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private volatile boolean closed;
    private MicRelay relay;
    private volatile boolean pairingOffline;
    private PeerConnectionFactory factory;
    private JavaAudioDeviceModule device;
    private final VoiceOutput output = new VoiceOutput(() -> execute(this::useNativePlayout));
    private boolean nativePlayout;
    private LinkAddress address;
    private Bitmap qr;
    private final MicRoster roster = new MicRoster();
    private MicRoster.Seat[] lastSeats;
    private final Map<String, Call> calls = new LinkedHashMap<>();
    private String lastState;
    private SharedPreferences preferences;
    private volatile MicTuning tuning = MicTuning.DEFAULT;
    private long networkLostAt;
    private int lastMvVolume = -1;
    private boolean gainPending;
    private java.util.concurrent.ScheduledFuture<?> restoreMusic;

    private void adjustVoices() {
        if (gainPending || closed) return;
        double power = 0;
        for (Call call : calls.values()) {
            double voice = call.requestedGain();
            power += voice*voice;
        }
        double scale = VoiceMix.scale(power);
        boolean moving = false;
        for (Call call : calls.values()) {
            if (call.track == null) continue;
            double target = call.requestedGain()*scale;
            double next = VoiceMix.step(call.gain,target);
            call.setGain(next);
            moving |= next != target;
        }
        if (moving) {
            gainPending = true;
            worker.schedule(() -> {
                gainPending = false;
                if (!closed && relay!=null) adjustVoices();
            }, 16, TimeUnit.MILLISECONDS);
        }
    }

    MicSession(Context context, PhoneSongs songs, Listener listener) {
        this.songs = songs;
        this.context = context.getApplicationContext();
        this.listener = listener;
    }


    boolean reconnecting() { return pairingOffline; }

    void start() {
        worker.execute(() -> {
            try {
                preferences = context.getSharedPreferences("mic_tuning", Context.MODE_PRIVATE);
                tuning = MicTuning.restore(preferences.getString("defaults", null));
                output.room = preferences.getInt("tv_room", 0);
                address = MicNetwork.localAddress(context);
                relay = new MicRelay(context.getString(R.string.mic_origin), this::request,
                        online -> execute(() -> updateRelay(online)));
                if (closed) return;
                relay.start();
                worker.scheduleWithFixedDelay(this::check, 2, 2, TimeUnit.SECONDS);
            } catch (Exception | LinkageError e) {
                Log.w("PhoneMic", "Pairing startup failed", e);
                fail(address == null ? "请连接家庭 Wi-Fi 或有线网络" : "连接服务启动失败，请重试");
            }
        });
    }

    private void updateRelay(boolean online) {
        if (closed || relay == null) return;
        pairingOffline = !online;
        if (!online) qr = null;
        else if (qr == null) {
            try { qr = encode(relay.pairingUrl()); }
            catch (Exception e) { fail("二维码生成失败，请重试"); return; }
        }
        status();
    }

    private static Bitmap encode(String url) throws Exception {
        BitMatrix bits = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0);
        int side = bits.getWidth();
        int[] colors = new int[side * side];
        for (int i = 0; i < colors.length; i++) colors[i] = bits.get(i % side, i / side) ? 0xff10111a : 0xffffffff;
        return Bitmap.createBitmap(colors, side, side, Bitmap.Config.ARGB_8888);
    }

    private void publish(String state) {
        if (pairingOffline) state = "配对服务暂时不可用，正在重连";
        final String display = state;
        // All phones share one MV. Its level depends on whether anyone is singing,
        // never on the number of phones or which one last sent a heartbeat.
        int level = 100;
        for (Call call : calls.values()) {
            if (!call.muted && call.volume > 0 && call.hasAudioOrStarting()) {
                level = tuning.mv;
                break;
            }
        }
        // Avoid a brief music surge during a quick mute, handoff or reconnect.
        if (level<100 || relay==null) {
            if (restoreMusic!=null) restoreMusic.cancel(false);
            restoreMusic=null;
        } else if (lastMvVolume>=0 && lastMvVolume<100) {
            if (restoreMusic==null) {
                restoreMusic=worker.schedule(() -> {
                    if (!closed && relay!=null) {
                        lastMvVolume=-1;
                        status();
                    }
                    restoreMusic=null;
                }, 1100, TimeUnit.MILLISECONDS);
            }
            level=lastMvVolume;
        }
        MicRoster.Seat[] seats = relay == null ? new MicRoster.Seat[MicRoster.CAPACITY] : roster.snapshot();
        if (state.equals(lastState) && level == lastMvVolume && Arrays.equals(lastSeats, seats)) return;
        lastSeats = seats;
        lastState = state;
        lastMvVolume = level;
        final int gain = level;
        Bitmap image = qr;
        ui.post(() -> { if (!closed) listener.changed(this, image, display, seats, gain); });
    }

    private void check() {
        long now = SystemClock.elapsedRealtime();
        try {
            if (!address.equals(MicNetwork.localAddress(context))) {
                fail("网络地址已变化，请重新配对");
                return;
            }
            networkLostAt = 0;
        } catch (Exception e) {
            // Brief Wi-Fi roaming can temporarily clear the active network.
            if (networkLostAt == 0) networkLostAt = now;
            if (now - networkLostAt >= 10000) {
                fail("网络已断开，请恢复后重新配对");
                return;
            }
        }
        for (Call guest : new ArrayList<>(guests.values())) {
            if (now - guest.lastSeen > 16000) drop(guest, "");
        }
        for (Call call : new ArrayList<>(calls.values())) {
            if (SystemClock.elapsedRealtime() - call.lastSeen > 9000) drop(call,"手机已断开，可重新连接");
            else if (call.connected) call.stats();
        }
        if (!calls.isEmpty()) status();
    }

    private void fail(String message) {
        release();
        publish(message);
        worker.shutdown();
    }

    private void release() {
        pairingOffline = false;
        if (relay != null) { relay.close(); relay = null; }
        for (Call call : calls.values()) call.dispose();
        calls.clear();
        for (Call guest : guests.values()) guest.dispose();
        guests.clear();
        songs.close();
        if (factory != null) { factory.dispose(); factory = null; }
        device = null;
        qr = null;
    }

    void close() {
        closed = true;
        execute(() -> {
            release();
            worker.shutdown();
        });
    }

    private void execute(Runnable work) {
        try { worker.execute(work); } catch (RejectedExecutionException ignored) { /* Already closed. */ }
    }

    private String request(String path, String client, String body) throws Exception {
        return worker.submit(() -> {
            if (closed || relay == null) return null;
            if (roster.blocked(client)) return "removed";
            if ("/songs".equals(path)) {
                if (guests.size() >= 6 || guests.containsKey(client)) return null;
                String offer = MicSdp.filter(body, "", true, true);
                Call guest = new Call(client);
                guest.orders = songs.new Guest();
                guests.put(client, guest);
                try {
                    if (factory == null) createFactory();
                    return guest.answer(offer);
                } catch (Exception | LinkageError e) {
                    drop(guest, "");
                    throw new IOException();
                }
            }
            if ("/ready".equals(path)) return calls.size() < MicRoster.CAPACITY
                    ? tuning.forReceiver() : null;
            if ("/join".equals(path) || "/rejoin".equals(path)) {
                Call prior = calls.get(client);
                if (prior != null && !"/rejoin".equals(path)) return null;
                if (prior == null && calls.size() >= MicRoster.CAPACITY) return null;
                String offer = MicSdp.filter(body, "", true);
                if (roster.join(client, "/rejoin".equals(path)) == null) return null;
                Call call = new Call(client);
                call.reconnecting = "/rejoin".equals(path);
                calls.put(client,call);
                if (prior != null) {
                    // Carry the current mix through renegotiation without briefly raising the MV.
                    call.lastAudio = prior.lastAudio;
                    call.volume = prior.volume;
                    call.muted = prior.muted;
                    call.setPhoneEffects(prior.phoneEffects);
                    prior.dispose();
                }
                try {
                    if (factory == null) createFactory();
                    status();
                    return call.answer(offer);
                } catch (Exception | LinkageError e) {
                    Log.w("PhoneMic", "Audio connection failed", e);
                    drop(call,"连接未成功，请在手机上重试");
                    throw new IOException();
                }
            }
            throw new IllegalArgumentException("Unexpected pairing operation");
        }).get(10, TimeUnit.SECONDS);
    }

    private String control(Call call, String path, String body) {
        if ("/identify".equals(path)) {
            roster.identify(call.id, body);
            status();
            return Integer.toString(roster.find(call.id).number);
        }
        if ("/leave".equals(path)) {
            if (!body.isEmpty()) saveEdits(body.split(":", -1));
            drop(call,"手机已断开，可重新连接");
            return "ok";
        }
        boolean mix = "/mix".equals(path);
        if (!mix && !"/pulse".equals(path)) return null;
        String[] levels = body.split(":", -1);
        boolean muted = "muted".equals(levels[0]);
        int voice = muted ? 0 : percent(levels[0]);
        if (mix) {
            saveEdits(levels);
            if (levels.length == 5 && !levels[4].isEmpty()) call.setPhoneEffects("1".equals(levels[4]));
        }
        call.lastSeen = SystemClock.elapsedRealtime();
        call.hasLevel = true;
        call.muted = muted;
        call.volume = voice;
        if (voice==0) call.setGain(0);
        status();
        return mix ? call.received + ":" + tuning.mv + ":" + roster.find(call.id).number : Long.toString(call.received);
    }

    private void saveEdits(String[] levels) {
        MicTuning next = tuning.update(levels);
        if (next == tuning) return;
        tuning = next;
        preferences.edit().putString("defaults", next.encode()).apply();
    }

    private static int percent(String value) {
        return Math.max(0, Math.min(100, Integer.parseInt(value)));
    }

    void setRoom(int value) {
        output.room = Math.max(0, Math.min(value, 100));
    }

    // Called on the session worker. Never leave both outputs audible.
    private void useNativePlayout() {
        if (nativePlayout || closed || device == null) return;
        nativePlayout = true;
        output.disable();
        for (Call call : calls.values()) {
            call.detachInput();
            if (call.track != null) call.track.setVolume(Math.max(0, call.gain));
        }
        device.setSpeakerMute(false);
        Log.w("PhoneMic", "Using standard microphone playout");
    }

    private void createFactory() {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false).createInitializationOptions());
        AudioAttributes media = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        JavaAudioDeviceModule audio = JavaAudioDeviceModule.builder(context)
                .setAudioAttributes(media).setUseLowLatency(true).setEnableVolumeLogger(false)
                .setPlaybackSamplesReadyCallback(ignored -> output.playFrame())
                .setAudioTrackErrorCallback(new JavaAudioDeviceModule.AudioTrackErrorCallback() {
                    private void failed() {
                        execute(() -> {
                            for (Call call : new ArrayList<>(calls.values())) drop(call,"人声播放失败，请重新连接");
                        });
                    }
                    @Override public void onWebRtcAudioTrackInitError(String error) { failed(); }
                    @Override public void onWebRtcAudioTrackStartError(JavaAudioDeviceModule.AudioTrackStartErrorCode code, String error) { failed(); }
                    @Override public void onWebRtcAudioTrackError(String error) { failed(); }
                }).createAudioDeviceModule();
        try {
            device = audio;
            audio.setSpeakerMute(!nativePlayout);
            PeerConnectionFactory.Options options = new PeerConnectionFactory.Options();
            options.disableNetworkMonitor = true;
            factory = PeerConnectionFactory.builder().setOptions(options).setAudioDeviceModule(audio).createPeerConnectionFactory();
        } finally { audio.release(); }
    }

    private void status() {
        adjustVoices();
        int active = 0, connected = 0;
        for (Call call : calls.values()) {
            MicRoster.State state = call.state();
            roster.update(call.id, state);
            if (roster.find(call.id).connected()) connected++;
            if (state == MicRoster.State.LIVE) active++;
        }
        if (calls.isEmpty()) publish("等待手机扫码");
        else if (connected == 0) publish("手机连接中");
        else publish(connected + " 部连接 · " + active + " 部开麦");
    }

    void removePhone(String client) {
        execute(() -> {
            Call call = calls.get(client);
            if (!closed && call != null) drop(call, "已移除手机", true);
        });
    }

    private void drop(Call call, String message) {
        drop(call, message, false);
    }

    private void drop(Call call, String message, boolean kick) {
        if (call.orders != null) {
            if (guests.get(call.id) == call) {
                guests.remove(call.id);
                call.dispose();
            }
            return;
        }
        if (calls.get(call.id) != call) return;
        calls.remove(call.id);
        MicRoster.Seat notice = roster.leave(call.id, kick);
        call.dispose();
        if (calls.isEmpty()) publish(message);
        else status();
        if (notice != null) worker.schedule(() -> {
            if (closed || relay == null) return;
            roster.clearNotice(notice);
            status();
        }, 5, TimeUnit.SECONDS);
    }

    private final class Call implements PeerConnection.Observer, DataChannel.Observer {
        final String id;
        final CompletableFuture<Void> gathered = new CompletableFuture<>();
        final StringBuffer candidates = new StringBuffer();
        long lastSeen = SystemClock.elapsedRealtime();
        long received, lastAudio, connectedAt;
        PeerConnection peer;
        DataChannel channel;
        AudioTrack track;
        VoiceInput input;
        AudioTrackSink sink;
        boolean phoneEffects;
        boolean connected, muted, hasLevel, reconnecting;
        int volume;

        PhoneSongs.Guest orders;
        Call(String id) { this.id = id; }

        String answer(String offer) throws Exception {
            PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(Collections.emptyList());
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            config.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
            config.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED;
            config.audioJitterBufferFastAccelerate = true;
            peer = factory.createPeerConnection(config, this);
            if (peer == null) throw new IOException();
            peer.setAudioRecording(false);
            DataChannel.Init options = new DataChannel.Init();
            options.negotiated = true;
            options.id = 0;
            channel = peer.createDataChannel(orders == null ? "mix" : "songs", options);
            if (channel == null) throw new IOException();
            channel.registerObserver(this);
            SdpResult incoming = new SdpResult();
            peer.setRemoteDescription(incoming, new SessionDescription(SessionDescription.Type.OFFER, offer));
            incoming.await();
            for (RtpReceiver receiver : peer.getReceivers()) {
                if (receiver.track() instanceof AudioTrack) track = (AudioTrack) receiver.track();
            }
            if (orders == null && track == null) throw new IOException();
            if (orders == null && !nativePlayout) attachInput();
            setGain(0);
            SdpResult answer = new SdpResult();
            peer.createAnswer(answer, new MediaConstraints());
            SdpResult outgoing = new SdpResult();
            peer.setLocalDescription(outgoing, answer.await());
            outgoing.await();
            gathered.get(3, TimeUnit.SECONDS);
            lastSeen = SystemClock.elapsedRealtime();
            String sdp = peer.getLocalDescription().description;
            if (!sdp.contains("a=candidate:")) sdp += candidates;
            if (!sdp.contains("a=candidate:")) throw new IOException("No local ICE candidate");
            return MicSdp.filter(sdp, address.getAddress().getHostAddress(), false, orders != null);
        }

        @Override public void onBufferedAmountChange(long previous) {}
        @Override public void onStateChange() {}
        @Override public void onMessage(DataChannel.Buffer message) {
            if (message.binary || message.data.remaining() > 384) return;
            // Native memory is valid only until this callback returns.
            String text = StandardCharsets.UTF_8.decode(message.data).toString();
            execute(() -> {
                if (closed || channel == null) return;
                if (orders != null) {
                    if (guests.get(id) != this) return;
                    lastSeen = SystemClock.elapsedRealtime();
                    if (text.equals("bye")) { drop(this, ""); return; }
                    orders.receive(text, reply -> execute(() -> {
                        if (!closed && guests.get(id) == this && channel != null &&
                                channel.state() == DataChannel.State.OPEN && channel.bufferedAmount() < 32768)
                            channel.send(new DataChannel.Buffer(ByteBuffer.wrap(reply), false));
                    }));
                    return;
                }
                if (calls.get(id) != this) return;
                String[] parts = text.split("\n", 3);
                if (parts.length != 3 || !parts[0].matches("[0-9]{1,10}")) return;
                try {
                    String result = control(this, "/" + parts[1], parts[2]);
                    if (result != null && channel != null) {
                        byte[] reply = (parts[0] + "\n" + result).getBytes(StandardCharsets.UTF_8);
                        channel.send(new DataChannel.Buffer(ByteBuffer.wrap(reply), false));
                    }
                } catch (IllegalArgumentException ignored) { /* Invalid control message. */ }
            });
        }

        private void attachInput() {
            VoiceInput source = new VoiceInput();
            source.setPhoneEffects(phoneEffects);
            if (!output.add(source)) {
                useNativePlayout();
                return;
            }
            input = source;
            sink = (pcm, bits, rate, channels, frames, time) -> {
                if (!source.receive(pcm, bits, rate, channels, frames)) {
                    execute(() -> { if (input == source) useNativePlayout(); });
                }
            };
            try {
                track.addSink(sink);
            } catch (RuntimeException | LinkageError e) {
                sink = null;
                useNativePlayout();
            }
        }
        private void detachInput() {
            if (sink != null) track.removeSink(sink);
            sink = null;
            if (input != null) output.remove(input);
            input = null;
        }
        private void setPhoneEffects(boolean enabled) {
            phoneEffects = enabled;
            if (input != null) input.setPhoneEffects(enabled);
        }

        double gain=-1;
        double requestedGain() {
            return !muted && track!=null && connected && hasAudioOrStarting() ? volume/100.0 : 0;
        }
        void setGain(double next) {
            if (track==null || gain==next) return;
            if (input != null) input.setLevel(next);
            else track.setVolume(next);
            gain=next;
        }
        MicRoster.State state() {
            if (!connected) return reconnecting || connectedAt != 0 ? MicRoster.State.RECONNECTING : MicRoster.State.JOINING;
            if (SystemClock.elapsedRealtime() - lastSeen > 5500) return MicRoster.State.RECONNECTING;
            if (!hasLevel) return MicRoster.State.READY;
            if (muted || volume == 0) return MicRoster.State.MUTED;
            if (receiving()) return MicRoster.State.LIVE;
            return hasAudioOrStarting() ? MicRoster.State.READY : MicRoster.State.RECONNECTING;
        }
        boolean receiving() { return received > 0 && SystemClock.elapsedRealtime() - lastAudio < 6500; }
        boolean hasAudioOrStarting() {
            long now = SystemClock.elapsedRealtime();
            return (lastAudio > 0 && now - lastAudio < 6500) || (connected && now - connectedAt < 6500);
        }
        void dispose() {
            detachInput();
            if (orders != null) orders.close();
            if (channel != null) {
                channel.unregisterObserver();
                channel.dispose();
                channel = null;
            }
            if (peer != null) peer.dispose();
            peer = null;
            track = null;
        }

        void stats() {
            peer.getStats(report -> {
                for (livekit.org.webrtc.RTCStats stat : report.getStatsMap().values()) {
                    if (!"inbound-rtp".equals(stat.getType())) continue;
                    Map<String, Object> m = stat.getMembers();
                    Object packets = m.get("packetsReceived");
                    if (packets instanceof Number) execute(() -> {
                        if (calls.get(id) != this) return;
                        long count = ((Number) packets).longValue();
                        if (count > received) lastAudio = SystemClock.elapsedRealtime();
                        received = count;
                        if (input != null && count > 0 && gain > 0 &&
                                SystemClock.elapsedRealtime() - connectedAt > 3500 &&
                                (input.frames == 0 || output.ticks() == 0)) useNativePlayout();
                        status();
                    });
                }
            });
        }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(null);
        }
        @Override public void onConnectionChange(PeerConnection.PeerConnectionState state) {
            execute(() -> {
                if (orders != null) {
                    if (state == PeerConnection.PeerConnectionState.FAILED || state == PeerConnection.PeerConnectionState.CLOSED)
                        drop(this, "");
                    return;
                }
                if (calls.get(id) != this) return;
                connected = state == PeerConnection.PeerConnectionState.CONNECTED;
                if (connected) connectedAt = SystemClock.elapsedRealtime();
                if (state == PeerConnection.PeerConnectionState.FAILED || state == PeerConnection.PeerConnectionState.CLOSED)
                    drop(this,"手机已断开，可重新连接");
                else status();
            });
        }
        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {}
        @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
        @Override public void onIceConnectionReceivingChange(boolean receiving) {}
        @Override public void onIceCandidate(IceCandidate candidate) {
            candidates.append("a=").append(candidate.sdp).append("\r\n");
        }
        @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
        @Override public void onAddStream(MediaStream stream) {}
        @Override public void onRemoveStream(MediaStream stream) {}
        @Override public void onDataChannel(DataChannel channel) {}
        @Override public void onRenegotiationNeeded() {}
    }

    private static final class SdpResult implements SdpObserver {
        final CompletableFuture<SessionDescription> result = new CompletableFuture<>();
        SessionDescription await() throws Exception { return result.get(2, TimeUnit.SECONDS); }
        @Override public void onCreateSuccess(SessionDescription sdp) { result.complete(sdp); }
        @Override public void onSetSuccess() { result.complete(null); }
        @Override public void onCreateFailure(String error) { result.completeExceptionally(new IOException(error)); }
        @Override public void onSetFailure(String error) { result.completeExceptionally(new IOException(error)); }
    }
}
