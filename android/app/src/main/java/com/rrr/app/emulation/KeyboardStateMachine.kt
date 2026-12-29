package com.rrr.app.emulation

/** Mode d'envoi du clavier virtuel (§4.6). */
enum class KeyboardInputMode(val label: String) {
    /** Mode jeu (par défaut) : toutes les touches passent en HID et peuvent être maintenues. */
    GAME("JEU"),
    /** Mode texte : les caractères imprimables sans modificateur raccourci partent en Unicode. */
    TEXT("TEXTE"),
}

/**
 * Décision pure et testable : doit-on envoyer la touche via HID ([KeyboardStateMachine.press]/release)
 * plutôt qu'en texte Unicode ?
 *
 * En mode jeu, toute touche (y compris les lettres, chiffres et Alt Gr) passe par HID.
 */
fun shouldSendAsHid(
    mode: KeyboardInputMode,
    printable: Boolean,
    hasShortcutModifier: Boolean,
): Boolean = mode == KeyboardInputMode.GAME || !printable || hasShortcutModifier

/**
 * Machine à états du clavier RRR, indépendante de l'UI pour être testable.
 *
 * Responsabilités :
 * - maintenir l'état réel des touches envoyées au PC (modificateurs + usages HID) ;
 * - envoyer une impulsion CAPS_LOCK (usage HID 0x39) au PC lorsque Verr. Maj bascule,
 *   afin que la casse réelle du PC suive l'affichage ;
 * - gérer le Shift « one-shot » (une touche majuscule) sans le relâcher tant que
 *   d'autres touches appuyées l'utilisent encore ;
 * - détecter le double-tap Shift (bascule Verr. Maj) sans interférer avec un
 *   Shift maintenu ni avec des combinaisons de touches ;
 * - résoudre la couche Fn (flèches ↔ Début/Fin/Page/Insert).
 */
class KeyboardStateMachine(
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    data class Result(
        val state: InputState.Keyboard,
        val emitCapsLockTap: Boolean,
        val capsLocked: Boolean,
        val oneShotShift: Boolean,
        val fnActive: Boolean,
    )

    private val heldLogical = linkedSetOf<KeyboardKey>()
    private val resolvedByLogical = mutableMapOf<KeyboardKey, KeyboardKey>()
    private val oneShotConsumers = mutableSetOf<KeyboardKey>()

    private var capsLocked = false
    private var oneShotShift = false
    private var fnActive = false
    /** CAPS_LOCK reste appuyé le temps d'un court impulse pour être vu par le PC. */
    private var capsLockInjected = false

    private var shiftDownAt = 0L
    private var shiftTapEligible = false
    private var lastShiftTapAt = 0L

    val isCapsLocked: Boolean get() = capsLocked
    val isOneShotShift: Boolean get() = oneShotShift
    val isFnActive: Boolean get() = fnActive
    val isShiftHeld: Boolean
        get() = KeyboardKey.LEFT_SHIFT in resolvedByLogical.values ||
            KeyboardKey.RIGHT_SHIFT in resolvedByLogical.values

    fun resolve(key: KeyboardKey): KeyboardKey = if (!fnActive) key else when (key) {
        KeyboardKey.ARROW_LEFT -> KeyboardKey.HOME
        KeyboardKey.ARROW_RIGHT -> KeyboardKey.END
        KeyboardKey.ARROW_UP -> KeyboardKey.PAGE_UP
        KeyboardKey.ARROW_DOWN -> KeyboardKey.PAGE_DOWN
        KeyboardKey.DELETE -> KeyboardKey.INSERT
        else -> key
    }

    fun press(key: KeyboardKey): Result {
        when (key) {
            KeyboardKey.FN -> {
                fnActive = !fnActive
                return result(emitCapsLockTap = false)
            }

            KeyboardKey.CAPS_LOCK -> {
                toggleCapsLock()
                return result(emitCapsLockTap = true)
            }

            KeyboardKey.LEFT_SHIFT, KeyboardKey.RIGHT_SHIFT -> {
                shiftTapEligible = heldLogical.none { !it.isModifier }
                shiftDownAt = nowMillis()
                // Un Shift physique physiquement maintenu remplace le Shift one-shot.
                if (oneShotShift) clearOneShot()
                addHeld(key, key)
                return result(emitCapsLockTap = false)
            }

            else -> {
                if (isModifierKey(key)) {
                    addHeld(key, key)
                    return result(emitCapsLockTap = false)
                }

                if (isShiftHeld) shiftTapEligible = false
                val mapped = resolve(key)
                addHeld(key, mapped)
                if (oneShotShift) oneShotConsumers.add(key)
                return result(emitCapsLockTap = false)
            }
        }
    }

    fun release(key: KeyboardKey): Result {
        when (key) {
            KeyboardKey.FN, KeyboardKey.CAPS_LOCK -> return result(emitCapsLockTap = false)

            KeyboardKey.LEFT_SHIFT, KeyboardKey.RIGHT_SHIFT -> {
                val duration = nowMillis() - shiftDownAt
                if (shiftTapEligible && duration in 0..SHORT_TAP_MS) {
                    val now = nowMillis()
                    if (now - lastShiftTapAt <= DOUBLE_TAP_MS) {
                        toggleCapsLock()
                        lastShiftTapAt = 0L
                        removeHeld(key)
                        return result(emitCapsLockTap = true)
                    }
                    oneShotShift = true
                    lastShiftTapAt = now
                } else {
                    lastShiftTapAt = 0L
                }
                shiftTapEligible = false
                removeHeld(key)
                return result(emitCapsLockTap = false)
            }

            else -> {
                removeHeld(key)
                oneShotConsumers.remove(key)
                // Le Shift one-shot n'est relâché que lorsque toutes les touches
                // qui l'ont consommé ont été relâchées.
                if (oneShotShift && oneShotConsumers.isEmpty()) {
                    oneShotShift = false
                }
                return result(emitCapsLockTap = false)
            }
        }
    }

    /** Termine l'impulsion CAPS_LOCK envoyée au PC. */
    fun finishCapsLockTap(): Result {
        capsLockInjected = false
        return result(emitCapsLockTap = false)
    }

    /** Relâche toutes les touches ; conserve le dernier état connu de Verr. Maj du PC. */
    fun releaseAll(): Result {
        heldLogical.clear()
        resolvedByLogical.clear()
        clearOneShot()
        capsLockInjected = false
        fnActive = false
        shiftTapEligible = false
        lastShiftTapAt = 0L
        return result(emitCapsLockTap = false)
    }

    private fun toggleCapsLock() {
        capsLocked = !capsLocked
        capsLockInjected = true
        clearOneShot()
    }

    private fun clearOneShot() {
        oneShotShift = false
        oneShotConsumers.clear()
    }

    private fun addHeld(logical: KeyboardKey, mapped: KeyboardKey) {
        heldLogical.add(logical)
        resolvedByLogical[logical] = mapped
    }

    private fun removeHeld(logical: KeyboardKey) {
        heldLogical.remove(logical)
        resolvedByLogical.remove(logical)
    }

    private fun result(emitCapsLockTap: Boolean): Result {
        val effective = resolvedByLogical.values.toMutableSet()
        if (oneShotShift && oneShotConsumers.isNotEmpty() && !isShiftHeld) {
            effective.add(KeyboardKey.LEFT_SHIFT)
        }
        if (capsLockInjected) {
            effective.add(KeyboardKey.CAPS_LOCK)
        }
        return Result(
            state = InputState.Keyboard(effective.toSet()),
            emitCapsLockTap = emitCapsLockTap,
            capsLocked = capsLocked,
            oneShotShift = oneShotShift,
            fnActive = fnActive,
        )
    }

    private fun isModifierKey(key: KeyboardKey): Boolean = key.modifierBit != 0

    companion object {
        const val SHORT_TAP_MS = 250L
        const val DOUBLE_TAP_MS = 300L
        /** Durée de l'impulsion CAPS_LOCK : > 50 ms (intervalle STATE) pour garantir sa réception. */
        const val CAPS_LOCK_PULSE_MS = 120L
    }
}
