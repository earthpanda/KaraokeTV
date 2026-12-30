package com.earthpanda.karaoketv;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;

import java.util.Arrays;

import static com.earthpanda.karaoketv.VocalProcessor.FRAMES;
import static com.earthpanda.karaoketv.VocalProcessor.RATE;

/** One media output for all microphones. The WebRTC playout callback supplies the clock. */
final class VoiceOutput {
    private static final String TAG = "VoiceOutput";
    private final VoiceInput[] inputs = new VoiceInput[MicRoster.CAPACITY];
    private final float[] sum = new float[FRAMES];
    private final short[] pcm = new short[FRAMES];
    private final VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
    private final Runnable failed;
    private AudioTrack player;
    private int count, writes, ticks;
    private boolean diagnostic;
    private boolean disabled;
    volatile int room;

    VoiceOutput(Runnable failed) {
        this.failed = failed;
    }

    synchronized boolean add(VoiceInput input) {
        if (disabled || count == inputs.length) return false;
        if (player == null) {
            try {
                int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) return false;
                player = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                        .setBufferSizeInBytes(Math.max(min, FRAMES * 2 * 3)).build();
                // A hardware burst may exceed 10 ms. Keep room for a complete
                // packet and let the shared device clock pace both tracks.
                player.setBufferSizeInFrames(3 * FRAMES);
                player.play();
                writes = ticks = 0;
                diagnostic = Log.isLoggable(TAG, Log.DEBUG);
            } catch (RuntimeException e) {
                release();
                return false;
            }
        }
        inputs[count++] = input;
        return true;
    }

    synchronized void remove(VoiceInput input) {
        for (int i = 0; i < count; i++) {
            if (inputs[i] != input) continue;
            inputs[i] = inputs[--count];
            inputs[count] = null;
            input.setLevel(0);
            if (count == 0) release();
            return;
        }
    }

    private void release() {
        if (player == null) return;
        player.release();
        player = null;
        Arrays.fill(sum, 0);
        Arrays.fill(pcm, (short) 0);
        playback.reset();
    }

    synchronized void disable() {
        disabled = true;
        release();
    }

    // Called after the decoder sinks for this tick. The original playout is muted
    // in the WebRTC device module only. Never change the device's media volume.
    synchronized void playFrame() {
        if (player == null || disabled) return;
        try {
            Arrays.fill(sum, 0);
            int active = 0;
            for (int i = 0; i < count; i++) if (inputs[i].mix(sum, room, playback)) active++;
            VoiceInput.render(sum, pcm);
            int offset = 0;
            while (offset < FRAMES) {
                int n = player.write(pcm, offset, FRAMES - offset, AudioTrack.WRITE_BLOCKING);
                if (n <= 0) {
                    disabled = true;
                    failed.run();
                    return;
                }
                offset += n;
            }
            playback.append(pcm);
            ticks++;
            if (active > 0 && ++writes % 250 == 1 && diagnostic) {
                Log.i(TAG, "Mixed inputs=" + active + " frames=" + writes
                        + " underruns=" + player.getUnderrunCount());
            }
        } catch (RuntimeException e) {
            disabled = true;
            failed.run();
        }
    }

    synchronized int ticks() { return ticks; }
}
