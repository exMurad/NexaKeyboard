package com.murad.nexakeyboard;

import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.SpeechRecognizer;

/**
 * v2.5.19 — Java RecognitionListener wrapper: kotlinc 1.9.24 cannot
 * override the Java default method onLanguageDetection ("overrides
 * nothing" — javac accepts it, kotlinc does not, verified with a small
 * repro in v2.5.17). This class forwards every callback to the Kotlin
 * listener and intercepts onLanguageDetection so the service can switch
 * the recognition language to the language actually spoken — the
 * recognizer's language-switch extra is only a hint and Murad's phone
 * ignores it, so the callback is the reliable path. The Bundle key for
 * the detected language is SpeechRecognizer.DETECTED_LANGUAGE
 * ("detected_language", verified in the API 34 android.jar stubs);
 * confidence comes from LANGUAGE_DETECTION_CONFIDENCE_LEVEL, when present.
 */
public class VoiceListener implements RecognitionListener {

    /** Called when the recognizer detects the spoken language. */
    public interface LanguageCallback {
        void onLanguageDetected(String languageTag, int confidenceLevel);
    }

    private final RecognitionListener delegate;
    private final LanguageCallback languageCallback;

    public VoiceListener(RecognitionListener delegate, LanguageCallback languageCallback) {
        this.delegate = delegate;
        this.languageCallback = languageCallback;
    }

    @Override
    public void onLanguageDetection(Bundle results) {
        String lang = null;
        int confidence = SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_UNKNOWN;
        if (results != null) {
            lang = results.getString(SpeechRecognizer.DETECTED_LANGUAGE);
            confidence = results.getInt(
                    SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL,
                    SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_UNKNOWN);
        }
        if (lang != null && languageCallback != null) {
            languageCallback.onLanguageDetected(lang, confidence);
        }
    }

    @Override
    public void onReadyForSpeech(Bundle params) {
        delegate.onReadyForSpeech(params);
    }

    @Override
    public void onBeginningOfSpeech() {
        delegate.onBeginningOfSpeech();
    }

    @Override
    public void onRmsChanged(float rmsdB) {
        delegate.onRmsChanged(rmsdB);
    }

    @Override
    public void onBufferReceived(byte[] buffer) {
        delegate.onBufferReceived(buffer);
    }

    @Override
    public void onEndOfSpeech() {
        delegate.onEndOfSpeech();
    }

    @Override
    public void onError(int error) {
        delegate.onError(error);
    }

    @Override
    public void onResults(Bundle results) {
        delegate.onResults(results);
    }

    @Override
    public void onPartialResults(Bundle partialResults) {
        delegate.onPartialResults(partialResults);
    }

    @Override
    public void onEvent(int eventType, Bundle params) {
        delegate.onEvent(eventType, params);
    }
}
