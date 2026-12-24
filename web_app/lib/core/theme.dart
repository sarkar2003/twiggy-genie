import 'package:flutter/material.dart';
import 'package:google_fonts/google_fonts.dart';

/// Design tokens mapped directly from design.md ("Estilo de Entretenimento Imersivo"):
/// Full dark cinematic UI, 8px radius, zero pure-white backgrounds, Helvetica + JetBrains Mono.
class TwiggyTheme {
  static const Color bg = Color(0xFF000000);       // Preto
  static const Color surface = Color(0xFF222222);  // Cinza Escuro
  static const Color surfaceAlt = Color(0xFF161616);
  static const Color primary = Color(0xFFE50914);  // Vermelho Streaming
  static const Color gold = Color(0xFFFFD700);     // Dourado
  static const Color purple = Color(0xFF800080);   // Roxo
  static const Color muted = Color(0xFFCCCCCC);    // Cinza Claro
  static const Color textPrimary = Color(0xFFF2F2F2);

  static TextStyle mono({double size = 12, Color color = muted, FontWeight weight = FontWeight.w500}) {
    return GoogleFonts.jetBrainsMono(fontSize: size, color: color, fontWeight: weight);
  }

  static ThemeData dark() {
    return ThemeData(
      useMaterial3: true,
      brightness: Brightness.dark,
      scaffoldBackgroundColor: bg,
      fontFamily: 'Helvetica',
      colorScheme: const ColorScheme.dark(
        primary: primary,
        secondary: gold,
        tertiary: purple,
        surface: surface,
        error: primary,
        onPrimary: textPrimary,
        onSurface: textPrimary,
      ),
      cardTheme: CardThemeData(
        color: surface,
        elevation: 0,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(8),
          side: BorderSide(color: muted.withValues(alpha: 0.16), width: 1),
        ),
      ),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: surfaceAlt,
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(8),
          borderSide: BorderSide(color: muted.withValues(alpha: 0.25)),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(8),
          borderSide: const BorderSide(color: primary, width: 2),
        ),
        hintStyle: TextStyle(color: muted.withValues(alpha: 0.6)),
      ),
      elevatedButtonTheme: ElevatedButtonThemeData(
        style: ElevatedButton.styleFrom(
          backgroundColor: primary,
          foregroundColor: textPrimary,
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
          textStyle: const TextStyle(fontWeight: FontWeight.w600),
        ),
      ),
    );
  }
}
