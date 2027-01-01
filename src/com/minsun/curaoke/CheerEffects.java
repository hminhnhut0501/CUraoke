package com.minsun.curaoke;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import java.util.Random;

/**
 * Lightweight zero-asset PCM sound synthesizer for Karaoke cheering & scoring fanfares.
 */
public final class CheerEffects {

    private static final int SR = 22050;

    private CheerEffects() { }

    public static void play(final String type) {
        new Thread(() -> {
            try {
                short[] pcm = synthesize(type);
                if (pcm == null || pcm.length == 0) return;
                AudioTrack track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setSampleRate(SR)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setBufferSizeInBytes(pcm.length * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();
                track.write(pcm, 0, pcm.length);
                track.play();
                Thread.sleep((pcm.length * 1000L) / SR + 150L);
                track.stop();
                track.release();
            } catch (Throwable ignored) {
            }
        }, "curaoke-sfx").start();
    }

    private static short[] synthesize(String type) {
        if ("applause".equals(type) || "cheer".equals(type)) {
            int n = (int) (SR * 1.1);
            short[] s = new short[n];
            Random r = new Random();
            for (int i = 0; i < n; i++) {
                double env = Math.sin(Math.PI * i / n);
                double clap = (i % 1800 < 350) ? 1.0 : 0.45;
                s[i] = (short) ((r.nextDouble() * 2.0 - 1.0) * 14000 * env * clap);
            }
            return s;
        }
        if ("whistle".equals(type)) {
            int n = (int) (SR * 0.6);
            short[] s = new short[n];
            double phase = 0;
            for (int i = 0; i < n; i++) {
                double t = (double) i / n;
                double freq = 1400 + 800 * Math.sin(Math.PI * t);
                phase += 2 * Math.PI * freq / SR;
                double env = Math.sin(Math.PI * t);
                s[i] = (short) (Math.sin(phase) * 12000 * env);
            }
            return s;
        }
        if ("drum".equals(type) || "badum".equals(type)) {
            int n = (int) (SR * 0.55);
            short[] s = new short[n];
            for (int i = 0; i < n; i++) {
                double t = (double) i / SR;
                double f = 140 * Math.exp(-t * 10) + 55;
                double env = Math.exp(-t * 7);
                s[i] = (short) (Math.sin(2 * Math.PI * f * t) * 18000 * env);
            }
            return s;
        }
        if ("horn".equals(type) || "score".equals(type)) {
            int[] notes = {523, 659, 784, 1046};
            int seg = (int) (SR * 0.14);
            short[] s = new short[notes.length * seg];
            for (int k = 0; k < notes.length; k++) {
                for (int i = 0; i < seg; i++) {
                    double env = 1.0 - (double) i / seg * 0.4;
                    s[k * seg + i] = (short) (Math.sin(2 * Math.PI * notes[k] * i / SR) * 13000 * env);
                }
            }
            return s;
        }
        // Default short chime (kiss/laugh/boo)
        int n = (int) (SR * 0.35);
        short[] s = new short[n];
        for (int i = 0; i < n; i++) {
            double t = (double) i / n;
            s[i] = (short) (Math.sin(2 * Math.PI * 880 * i / SR) * 11000 * (1.0 - t));
        }
        return s;
    }
}
