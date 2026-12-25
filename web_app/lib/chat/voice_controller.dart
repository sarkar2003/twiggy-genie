import 'package:flutter/foundation.dart';
import 'package:flutter_tts/flutter_tts.dart';
import 'package:speech_to_text/speech_to_text.dart';

/// Voice ordering controller using existing Flutter Web libraries:
/// - speech_to_text (Web Speech API, supports en-IN and hi-IN for Hinglish/Hindi)
/// - flutter_tts (window.speechSynthesis with sentence chunking for Chrome 15s cutoff)
class VoiceController extends ChangeNotifier {
  final SpeechToText _stt = SpeechToText();
  final FlutterTts _tts = FlutterTts();

  String localeId = 'en-IN'; // Toggle between 'en-IN' (Hinglish/English) and 'hi-IN' (Hindi)
  bool listening = false;
  bool autoSpeak = false;
  String liveTranscript = '';

  void toggleLocale() {
    localeId = localeId == 'en-IN' ? 'hi-IN' : 'en-IN';
    notifyListeners();
  }

  void toggleAutoSpeak() {
    autoSpeak = !autoSpeak;
    if (!autoSpeak) _tts.stop();
    notifyListeners();
  }

  Future<bool> toggleListen({required void Function(String finalText) onFinal}) async {
    if (listening) {
      await _stt.stop();
      listening = false;
      notifyListeners();
      return true;
    }
    final ok = await _stt.initialize(
      onStatus: (s) {
        if (s == 'done' || s == 'notListening') {
          listening = false;
          notifyListeners();
        }
      },
      onError: (_) {
        listening = false;
        notifyListeners();
      },
    );
    if (!ok) return false;
    listening = true;
    liveTranscript = '';
    notifyListeners();

    await _stt.listen(
      localeId: localeId,
      onResult: (result) {
        liveTranscript = result.recognizedWords;
        notifyListeners();
        if (result.finalResult && liveTranscript.trim().isNotEmpty) {
          listening = false;
          notifyListeners();
          onFinal(liveTranscript.trim());
        }
      },
    );
    return true;
  }

  Future<void> speak(String text) async {
    if (!autoSpeak || text.trim().isEmpty) return;
    await _tts.setLanguage(localeId);
    await _tts.setSpeechRate(0.95);
    await _tts.awaitSpeakCompletion(true);
    final chunks = text.split(RegExp(r'(?<=[.!?।])\s+'));
    for (final chunk in chunks) {
      if (chunk.trim().isEmpty) continue;
      await _tts.speak(chunk.trim());
    }
  }
}
