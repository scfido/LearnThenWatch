package scfido.learnthenwatch.tv;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/** Keeps one microphone stream open and directs PCM only into the currently displayed prompt. */
class LetterRecording {
    static final int RATE = LetterSampleStore.SAMPLE_RATE;
    static final int LETTER_SECONDS = 3;
    private static final int FRAME = RATE / 50;
    private static final Object MICROPHONE = new Object();
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled;
    private volatile Clip window;

    interface Listener {
        void ready();
        void failed(String error);
    }

    static final class Clip {
        final String label;
        final short[] samples;
        int size;

        Clip(String label, int seconds) {
            this.label = label;
            samples = new short[RATE * seconds];
        }

        String reviewProblem() {
            // Use received PCM, not wall time. A held remote may have sent no audio at all.
            if (size < RATE / 4 * Math.max(2, label.length()))
                return "收到的录音太短，请按住语音键重新录制。";
            if (!label.isEmpty() && !hasSound()) return "未收到清晰的字母发音，请重录。";
            return null;
        }

        void append(short[] input, int count) {
            int length = Math.min(count, samples.length - size);
            System.arraycopy(input, 0, samples, size, length);
            size += length;
        }

        boolean hasSound() {
            // Require 60 ms above the noise floor. Ignore DC offsets and isolated clicks.
            int audibleFrames = 0;
            for (int start = 0; start + FRAME <= size; start += FRAME) {
                long sum = 0, squares = 0;
                for (int i = start; i < start + FRAME; i++) {
                    int value = samples[i];
                    sum += value;
                    squares += (long) value * value;
                }
                if (squares * FRAME - sum * sum >= (long) FRAME * FRAME * 64 * 64
                        && ++audibleFrames >= 3) return true;
            }
            return false;
        }
    }

    LetterRecording(Listener listener) { this.listener = listener; }
    void start() { new Thread(this::run, "letter-recording").start(); }
    boolean isListening() { return !cancelled; }
    synchronized void beginWindow(String label, int seconds) { window = new Clip(label, seconds); }
    synchronized int receivedSamples() { return window == null ? 0 : window.size; }

    synchronized Clip endWindow() {
        Clip completed = window;
        window = null;
        return completed;
    }

    void cancel() { cancelled = true; endWindow(); }

    private void run() {
        try {
            synchronized (MICROPHONE) {
                if (!cancelled) capture();
            }
        } catch (RuntimeException failure) {
            Log.w("LearnThenWatch", "Letter recording failed", failure);
            post(() -> listener.failed("麦克风连接中断。请检查权限或麦克风开关，再继续录音。"));
        }
    }

    private void post(Runnable action) {
        main.post(() -> { if (!cancelled) action.run(); });
    }

    @SuppressLint("MissingPermission") // The foreground collection screen obtains RECORD_AUDIO.
    private void capture() {
        int channel = AudioFormat.CHANNEL_IN_MONO;
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        int minimum = AudioRecord.getMinBufferSize(RATE, channel, encoding);
        if (minimum <= 0) throw new IllegalStateException("Microphone does not support 16 kHz mono PCM");
        AudioRecord audio = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE, channel, encoding, Math.max(minimum, FRAME * 2 * 10));
        try {
            if (cancelled) return;
            if (audio.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Microphone not initialized");
            audio.startRecording();
            if (audio.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Microphone did not start");
            post(listener::ready);
            short[] buffer = new short[FRAME];
            Clip previous = null;
            boolean draining = false;
            while (!cancelled) {
                Clip target = window;
                if (target != previous) {
                    previous = target;
                    draining = true; // Drop audio already queued by the driver under the preceding prompt.
                }
                int count = audio.read(buffer, 0, buffer.length, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IllegalStateException("Microphone read failed (" + count + ")");
                if (target != null && !draining && count > 0) {
                    synchronized (this) {
                        if (target == window) target.append(buffer, count);
                    }
                }
                if (count < buffer.length) {
                    draining = false;
                    SystemClock.sleep(10);
                }
            }
        } finally {
            try { if (audio.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) audio.stop(); }
            finally { audio.release(); }
        }
    }
}
