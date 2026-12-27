package com.rrr.app.ui.control

import com.rrr.app.connection.Device
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.protocol.RrrStateCodec
import com.rrr.app.emulation.KeyboardKey
import com.rrr.app.emulation.KeyboardStateMachine
import com.rrr.app.ui.ControlSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Les 4 flèches du clavier portrait envoient les keycodes HID flèches vers Windows. */
class KeyboardArrowKeysTest {

    @Test
    fun arrowKeysEncodeToStandardHidUsagesAndReleaseCleanly() {
        assertEquals(0x52, KeyboardKey.ARROW_UP.usage)
        assertEquals(0x51, KeyboardKey.ARROW_DOWN.usage)
        assertEquals(0x50, KeyboardKey.ARROW_LEFT.usage)
        assertEquals(0x4F, KeyboardKey.ARROW_RIGHT.usage)

        val expected = mapOf(
            KeyboardKey.ARROW_UP to 0x52,
            KeyboardKey.ARROW_DOWN to 0x51,
            KeyboardKey.ARROW_LEFT to 0x50,
            KeyboardKey.ARROW_RIGHT to 0x4F,
        )
        for ((key, usage) in expected) {
            val machine = KeyboardStateMachine()
            machine.releaseAll()
            val pressed = machine.press(key).state
            assertTrue("$key doit être enfoncée", key in pressed.pressedKeys)

            val connection = ControlSender.toConnection(pressed) as KeyboardState
            assertEquals(listOf(usage), connection.usages)
            val encoded = RrrStateCodec.encode(Device.KEYBOARD, connection)
            assertEquals(connection, RrrStateCodec.decode(Device.KEYBOARD, encoded))

            val released = machine.release(key).state
            assertFalse("$key doit être relâchée", key in released.pressedKeys)
            assertEquals(emptyList<Int>(), (ControlSender.toConnection(released) as KeyboardState).usages)
        }
    }

    @Test
    fun portraitKeyboardFollowsGboardGridInAzertyAndQwerty() {
        for (layout in KeyboardLayout.entries) {
            val rows = portraitLetterRows(layout)
            assertEquals("$layout : 5 rangées", 5, rows.size)

            // Rangées 1 à 3 : 10 touches à 1 unité chacune, sans touche large.
            for (index in 0..2) {
                assertEquals("$layout : rangée ${index + 1} = 10 touches", 10, rows[index].size)
                assertEquals(
                    "$layout : rangée ${index + 1} = 10 unités",
                    10.0,
                    rows[index].sumOf { it.weight.toDouble() },
                    1e-3,
                )
                assertTrue(
                    "$layout : rangée ${index + 1} uniforme",
                    rows[index].all { it.weight == 1f },
                )
            }

            // Rangée 1 : chiffres 1…0 dans l'ordre, keycodes HID chiffres.
            assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), rows[0].map { it.label })
            assertEquals(
                listOf(
                    KeyboardKey.DIGIT_1, KeyboardKey.DIGIT_2, KeyboardKey.DIGIT_3,
                    KeyboardKey.DIGIT_4, KeyboardKey.DIGIT_5, KeyboardKey.DIGIT_6,
                    KeyboardKey.DIGIT_7, KeyboardKey.DIGIT_8, KeyboardKey.DIGIT_9,
                    KeyboardKey.DIGIT_0,
                ),
                rows[0].map { it.key },
            )

            // Rangées 2 et 3 : lettres propres à chaque disposition.
            val expectedTop = when (layout) {
                KeyboardLayout.AZERTY -> listOf("a", "z", "e", "r", "t", "y", "u", "i", "o", "p")
                KeyboardLayout.QWERTY -> listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
            }
            val expectedMid = when (layout) {
                KeyboardLayout.AZERTY -> listOf("q", "s", "d", "f", "g", "h", "j", "k", "l", "m")
                KeyboardLayout.QWERTY -> listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "'")
            }
            assertEquals("$layout : rangée 2", expectedTop, rows[1].map { it.label })
            assertEquals("$layout : rangée 3", expectedMid, rows[2].map { it.label })

            // Rangée 4 : ⇧ (1.35) + lettres (1 unité) + ▲ (1, calée à droite) + ⌫ (1.45).
            val row4 = rows[3]
            assertEquals(KeyboardKey.LEFT_SHIFT, row4.first().key)
            assertEquals(1.35f, row4.first().weight, 1e-3f)
            val up = row4[row4.lastIndex - 1]
            assertEquals("▲", up.label)
            assertEquals(KeyboardKey.ARROW_UP, up.key)
            assertEquals(1f, up.weight, 1e-3f)
            assertEquals(KeyboardKey.BACKSPACE, row4.last().key)
            assertEquals(1.45f, row4.last().weight, 1e-3f)
            assertTrue(
                "$layout : lettres de la rangée 4 à 1 unité",
                row4.subList(1, row4.size - 2).all { it.weight == 1f },
            )
            val expectedRow4Sum = if (layout == KeyboardLayout.AZERTY) 9.8 else 10.8
            assertEquals(
                "$layout : somme rangée 4",
                expectedRow4Sum,
                row4.sumOf { it.weight.toDouble() },
                1e-3,
            )

            // Rangée 5 : 123, Ctrl, Espace, ◀ ▼ ▶, ↵ avec les poids exacts du gabarit.
            val row5 = rows[4]
            assertEquals(listOf("123", "Ctrl", "Espace", "◀", "▼", "▶", "↵"), row5.map { it.label })
            assertEquals(
                listOf(1.35f, 1.15f, 2.8f, 1f, 1f, 1f, 1.45f),
                row5.map { it.weight },
            )
            assertEquals(9.75, row5.sumOf { it.weight.toDouble() }, 1e-3)
            assertTrue("«123 » bascule la vue", row5.first().viewToggle)
            assertTrue("Espace est la touche espace", row5[2].isSpace)

            // Les 4 flèches sont présentes dans la vue lettres, keycodes HID standard.
            val arrowKeys = setOf(
                KeyboardKey.ARROW_UP,
                KeyboardKey.ARROW_DOWN,
                KeyboardKey.ARROW_LEFT,
                KeyboardKey.ARROW_RIGHT,
            )
            val arrows = rows.flatten().filter { it.key in arrowKeys }
            assertEquals("$layout : 4 flèches", 4, arrows.size)
            assertEquals(
                listOf(0x52, 0x51, 0x50, 0x4F).sorted(),
                arrows.map { it.key.usage }.sorted(),
            )
            // T inversé : ▲ juste avant ⌫ (rangée 4), ◀ ▼ ▶ au milieu de la rangée 5.
            assertEquals(
                listOf(KeyboardKey.ARROW_LEFT, KeyboardKey.ARROW_DOWN, KeyboardKey.ARROW_RIGHT),
                row5.filter { it.key in arrowKeys }.map { it.key },
            )
        }
    }

    @Test
    fun portraitGeometryMatchesGboardValues() {
        // Gabarit Gboard : rangées de 46 dp, 4 dp entre touches, 6 dp entre rangées,
        // 3 dp de padding latéral — mesurés en dp (Float) pour rester testables.
        assertEquals(46f, PORTRAIT_ROW_HEIGHT_DP, 1e-3f)
        assertEquals(4, PORTRAIT_KEY_GAP_DP)
        assertEquals(6, PORTRAIT_ROW_GAP_DP)
        assertEquals(3, PORTRAIT_BOARD_PADDING_DP)

        // Bord à bord : chaque rangée est une liste de touches à poids strictement
        // positif réparti par `Modifier.weight` (aucune largeur fixe, aucun scroll).
        for (layout in KeyboardLayout.entries) {
            for ((index, row) in portraitLetterRows(layout).withIndex()) {
                assertTrue(
                    "$layout : rangée ${index + 1} sans poids nul",
                    row.all { it.weight > 0f },
                )
            }
            for ((index, row) in portraitSymbolRows().withIndex()) {
                assertTrue(
                    "$layout : rangée symboles ${index + 1} sans poids nul",
                    row.all { it.weight > 0f },
                )
            }
        }
    }

    @Test
    fun portraitSymbolsViewKeepsExistingHidKeycodes() {
        val rows = portraitSymbolRows()
        assertEquals("4 rangées de symboles", 4, rows.size)
        val all = rows.flatten()
        assertEquals(30, all.size)

        // Rangée 1 : les 8 modificateurs, keycodes HID existants.
        assertEquals(
            listOf("Tab", "Caps", "Win", "Alt", "AltGr", "Fn", "Esc", "Del"),
            rows[0].map { it.label },
        )
        val expectedModifiers = mapOf(
            "Tab" to KeyboardKey.TAB,
            "Caps" to KeyboardKey.CAPS_LOCK,
            "Win" to KeyboardKey.LEFT_GUI,
            "Alt" to KeyboardKey.LEFT_ALT,
            "AltGr" to KeyboardKey.RIGHT_ALT,
            "Fn" to KeyboardKey.FN,
            "Esc" to KeyboardKey.ESC,
            "Del" to KeyboardKey.DELETE,
        )
        for ((label, key) in expectedModifiers) {
            assertEquals("touche $label", key, all.first { it.label == label }.key)
        }

        // Ponctuation complète du gabarit, dans l'ordre, imprimable (injection Unicode).
        val punctuation = listOf(
            "&", "é", "\"", "'", "(", "-", "è",
            "_", "ç", "à", ")", "=", "^", "$",
            "ù", "*", ",", ";", ":", "!", "?",
        )
        val printable = all.filter { it.printable }
        assertEquals(21, printable.size)
        assertEquals(punctuation, printable.map { it.label })

        val expectedPunctuation = mapOf(
            "&" to KeyboardKey.DIGIT_1,
            "é" to KeyboardKey.DIGIT_2,
            "\"" to KeyboardKey.DIGIT_3,
            "'" to KeyboardKey.DIGIT_4,
            "(" to KeyboardKey.DIGIT_5,
            "-" to KeyboardKey.DIGIT_6,
            "è" to KeyboardKey.DIGIT_7,
            "_" to KeyboardKey.DIGIT_8,
            "ç" to KeyboardKey.DIGIT_9,
            "à" to KeyboardKey.DIGIT_0,
            ")" to KeyboardKey.MINUS,
            "=" to KeyboardKey.EQUAL,
            "^" to KeyboardKey.LEFT_BRACKET,
            "$" to KeyboardKey.RIGHT_BRACKET,
            "ù" to KeyboardKey.APOSTROPHE,
            "*" to KeyboardKey.BACKSLASH,
            "," to KeyboardKey.M,
            ";" to KeyboardKey.COMMA,
            ":" to KeyboardKey.PERIOD,
            "!" to KeyboardKey.SLASH,
            "?" to KeyboardKey.SLASH,
        )
        for ((label, key) in expectedPunctuation) {
            assertEquals("ponctuation $label", key, all.first { it.label == label }.key)
        }

        // Bouton ABC (bas gauche) : bascule locale, aucun keycode HID n'est envoyé.
        val abc = rows[3].first()
        assertEquals("ABC", abc.label)
        assertTrue("ABC est une bascule de vue", abc.viewToggle)
        assertEquals(29, all.count { !it.viewToggle })
    }

    @Test
    fun fnLayerMapsArrowsToNavigationKeys() {
        val machine = KeyboardStateMachine()
        machine.releaseAll()
        machine.press(KeyboardKey.FN)
        assertEquals(KeyboardKey.PAGE_UP, machine.resolve(KeyboardKey.ARROW_UP))
        assertEquals(KeyboardKey.PAGE_DOWN, machine.resolve(KeyboardKey.ARROW_DOWN))
        assertEquals(KeyboardKey.HOME, machine.resolve(KeyboardKey.ARROW_LEFT))
        assertEquals(KeyboardKey.END, machine.resolve(KeyboardKey.ARROW_RIGHT))
    }
}
