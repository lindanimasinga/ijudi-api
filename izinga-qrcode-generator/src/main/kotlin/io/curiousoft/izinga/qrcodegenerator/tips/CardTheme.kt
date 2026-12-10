package io.curiousoft.izinga.qrcodegenerator.tips

import java.awt.Color

/**
 * Visual theme for a QR tip card.
 *
 * DARK  — black background, white heading and code (original card style).
 * LIGHT — white background, near-black (#212121) heading and code.
 *
 * Both themes share the same card dimensions (638 x 1011), spacing, logo, fonts
 * and QR module (standard black-on-white).
 */
enum class CardTheme(val background: Color, val foreground: Color) {
    DARK(Color.BLACK, Color.WHITE),
    LIGHT(Color(0xFF, 0xFF, 0xFF), Color(0x21, 0x21, 0x21))
}
