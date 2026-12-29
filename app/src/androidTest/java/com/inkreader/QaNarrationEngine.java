package com.inkreader;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.util.Log;

/**
 * Test-APK-only deterministic TTS engine. Emits silence for the real Android
 * service queue, media playback and start/done/stop callbacks when a disposable
 * emulator cannot download a language voice. Never used for real narration.
 *
 * Java deliberately avoids shared Kotlin runtime classes stripped from a test APK.
 */
public final class QaNarrationEngine extends TextToSpeechService {
    private volatile boolean stopped;
    private String[] language = new String[] {"zho", "CHN", ""};

    @Override
    protected int onIsLanguageAvailable(String lang, String country, String variant) {
        return country == null || country.isEmpty()
                ? TextToSpeech.LANG_AVAILABLE : TextToSpeech.LANG_COUNTRY_AVAILABLE;
    }

    @Override
    protected String[] onGetLanguage() {
        return language.clone();
    }

    @Override
    protected int onLoadLanguage(String lang, String country, String variant) {
        language = new String[] {lang == null ? "zho" : lang,
                country == null ? "" : country, variant == null ? "" : variant};
        return onIsLanguageAvailable(lang, country, variant);
    }

    @Override
    protected void onStop() {
        stopped = true;
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        stopped = false;
        int length = request.getCharSequenceText().length();
        int millis = Math.max(3500, Math.min(9000, length * 250));
        Log.i("InkQaSpeech", "Deterministic synthesis: chars=" + length + " durationMs=" + millis);
        if (callback.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return;
        byte[] buffer = new byte[Math.max(2, callback.getMaxBufferSize() / 2 * 2)];
        int remaining = millis * 32;
        while (remaining > 0 && !stopped) {
            int count = Math.min(remaining, buffer.length);
            if (callback.audioAvailable(buffer, 0, count) != TextToSpeech.SUCCESS) return;
            remaining -= count;
        }
        if (!stopped) callback.done();
    }
}
