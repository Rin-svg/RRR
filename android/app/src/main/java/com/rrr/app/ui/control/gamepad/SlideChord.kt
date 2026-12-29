package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.rrr.app.emulation.GamepadButton
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.PI

/**
 * Slide-chord (glissé multi-boutons cumulatif) — pure logic, no Compose runtime.
 *
 * Une seule boucle de pointer events (GamepadControl) délègue ici toutes les décisions :
 *  - [SlideChord.claimZone] : résolution du pointeur au contact (priorité max, zones de
 *    groupe élargies d'une marge pour la prise en main à l'aveugle),
 *  - [SlideChord.sectorMask] : 8 secteurs cardinaux+diagonaux du D-pad (remplacement),
 *  - [SlideChord.softStickAnchor] : ancrage souple du centre du stick au premier contact,
 *  - [SlideChordState] : état par pointerId (cumul des boutons, latch trigger, dpad).
 *
 * Zéro allocation dans [SlideChordState.move] : masques Int primitifs, aucun List/Map.
 */
enum class SlideGroup {
    /** A/B/X/Y (Xbox) et Croix/Rond/Carré/Triangle (PS). */
    FACE,

    /** Back/Share/Create + Start/Options. */
    MENU,

    /** LB + LT (Xbox), L1 + L2 (PS). */
    SHOULDER_LEFT,

    /** RB + RT (Xbox), R1 + R2 (PS). */
    SHOULDER_RIGHT,

    /** D-pad à glissement fluide. */
    DPAD,

    /** 8 boutons du stick arcade (X, Y, RB, LB, A, B, RT, LT) : cumul jusqu'à la levée. */
    ARCADE,
}

/** Les 8 boutons d'action du stick arcade (identiques aux boutons de la manette). */
fun isArcadeSlideButton(button: GamepadButton): Boolean = when (button) {
    GamepadButton.X, GamepadButton.Y, GamepadButton.A, GamepadButton.B,
    GamepadButton.LB, GamepadButton.RB, GamepadButton.LT, GamepadButton.RT -> true
    else -> false
}

fun slideBit(button: GamepadButton): Int = 1 shl button.ordinal

/** Groupe slide-chord d'une zone pour la manette Arcade (les 8 boutons forment un seul groupe). */
fun slideGroupOfArcade(zone: HitZone): SlideGroup? = when (zone) {
    is HitZone.Button -> if (isArcadeSlideButton(zone.button)) SlideGroup.ARCADE else null
    is HitZone.RectButton -> if (isArcadeSlideButton(zone.button)) SlideGroup.ARCADE else null
    else -> null
}

/** Seuil de glissement par défaut : 85 % du rayon sur les boutons ronds. */
const val SLIDE_THRESHOLD = 0.85f
const val MIN_SLIDE_THRESHOLD = 0.45f
const val MAX_SLIDE_THRESHOLD = 1.25f

/**
 * Calcule le seuil effectif de glissement à partir du multiplicateur de confort.
 * - `scale = 1.0f` -> `0.85f` (comportement par défaut strictement inchangé).
 * - Plus bas = zone de capture plus serrée (moins d'accrochages involontaires).
 * - Plus haut = zone de capture plus large (enchaînement plus rapide).
 */
fun effectiveSlideThreshold(scale: Float): Float =
    (SLIDE_THRESHOLD * scale).coerceIn(MIN_SLIDE_THRESHOLD, MAX_SLIDE_THRESHOLD)

/** Groupe slide-chord d'une zone, ou null si la zone garde le chemin simple (Btn). */
fun slideGroupOf(zone: HitZone, device: com.rrr.app.compatibility.Device? = null): SlideGroup? = when (zone) {
    is HitZone.Button -> when {
        device == com.rrr.app.compatibility.Device.ARCADE && isArcadeSlideButton(zone.button) ->
            SlideGroup.ARCADE
        zone.button == GamepadButton.A || zone.button == GamepadButton.B ||
            zone.button == GamepadButton.X || zone.button == GamepadButton.Y -> SlideGroup.FACE
        zone.button == GamepadButton.BACK || zone.button == GamepadButton.START ||
            zone.button == GamepadButton.SHARE -> SlideGroup.MENU
        // Boutons LB/RB/LT/RT en HitZone.Button n'existent que sur le stick arcade.
        isArcadeSlideButton(zone.button) -> SlideGroup.ARCADE
        else -> null
    }
    is HitZone.RectButton -> when (zone.button) {
        GamepadButton.LB -> SlideGroup.SHOULDER_LEFT
        GamepadButton.RB -> SlideGroup.SHOULDER_RIGHT
        GamepadButton.BACK, GamepadButton.START, GamepadButton.SHARE -> SlideGroup.MENU
        else -> null
    }
    is HitZone.Trigger -> if (zone.isLeft) SlideGroup.SHOULDER_LEFT else SlideGroup.SHOULDER_RIGHT
    is HitZone.Dpad -> SlideGroup.DPAD
    else -> null
}

/** Progression analogique d'un trigger au contact (0.35 minimum près du haut, 1.0 en bas). */
fun triggerProgress(p: Offset, rect: Rect): Float {
    val norm = ((p.y - rect.top) / rect.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
    return (0.35f + 0.65f * norm).coerceIn(0f, 1f)
}

object SlideChord {

    /**
     * Zone gagnante au contact : une seule passe, aucune allocation, priorité max.
     * Les zones de groupe (glissé) sont élargies de [groupMargin] (design units) pour
     * faciliter la visée à l'aveugle ; les autres gardent leur géométrie exacte.
     */
    fun claimZone(zones: List<HitZone>, p: Offset, groupMargin: Float): HitZone? {
        var best: HitZone? = null
        var bestPriority = Int.MIN_VALUE
        for (zone in zones) {
            val margin = if (slideGroupOf(zone) != null) groupMargin else 0f
            if (zoneHits(zone, p, margin) && zone.priority > bestPriority) {
                best = zone
                bestPriority = zone.priority
            }
        }
        return best
    }

    private fun zoneHits(zone: HitZone, p: Offset, margin: Float): Boolean = when (zone) {
        is HitZone.Button -> hypot(p.x - zone.center.x, p.y - zone.center.y) <= zone.radius + margin
        is HitZone.RectButton -> rectHits(zone.rect, p, margin)
        is HitZone.Trigger -> rectHits(zone.rect, p, margin)
        is HitZone.Stick -> hypot(p.x - zone.center.x, p.y - zone.center.y) <= zone.radius
        is HitZone.Dpad -> hypot(p.x - zone.center.x, p.y - zone.center.y) <= zone.outerRadius + margin
        is HitZone.OpenKeyboard -> rectHits(zone.rect, p, 0f)
        is HitZone.TogglePcMode -> rectHits(zone.rect, p, 0f)
        is HitZone.Customize -> rectHits(zone.rect, p, 0f)
        is HitZone.Disconnect -> rectHits(zone.rect, p, 0f)
        is HitZone.ToggleGameAudio -> hypot(p.x - zone.center.x, p.y - zone.center.y) <= zone.radius
        is HitZone.ToggleGameAudioRect -> rectHits(zone.rect, p, 0f)
        is HitZone.ToggleProfile -> rectHits(zone.rect, p, 0f)
        is HitZone.RedirectArcade -> rectHits(zone.rect, p, 0f)
    }

    private fun rectHits(rect: Rect, p: Offset, margin: Float): Boolean =
        p.x >= rect.left - margin && p.x <= rect.right + margin &&
            p.y >= rect.top - margin && p.y <= rect.bottom + margin

    /**
     * Le point [p] est-il dans la zone de glissement du bouton [zone] ?
     * Cercles : [slideThreshold] du rayon (85 % par défaut : traverser le centre X→B
     * n'accroche ni Y ni A) ; rectangles : géométrie exacte.
     */
    fun insideSlide(
        zone: HitZone,
        p: Offset,
        slideThreshold: Float = SLIDE_THRESHOLD,
    ): Boolean = when (zone) {
        is HitZone.Button ->
            hypot(p.x - zone.center.x, p.y - zone.center.y) <=
                zone.radius * slideThreshold.coerceIn(MIN_SLIDE_THRESHOLD, MAX_SLIDE_THRESHOLD)
        is HitZone.RectButton -> zone.rect.contains(p)
        else -> false
    }

    /**
     * Masque D-pad à 8 secteurs d'angle (cardinales + diagonales), coordonnées écran (+y bas).
     * Retourne 0 dans le rayon mort ou hors du cercle (set vide → aucun bouton).
     */
    fun sectorMask(p: Offset, zone: HitZone.Dpad): Int {
        val dx = p.x - zone.center.x
        val dy = p.y - zone.center.y
        val dist = hypot(dx, dy)
        if (dist < zone.deadRadius || dist > zone.outerRadius) return 0
        val sector = (Math.round((atan2(dy, dx) / (PI / 4.0)).toDouble()).toInt() + 8) % 8
        val up = slideBit(GamepadButton.DPAD_UP)
        val down = slideBit(GamepadButton.DPAD_DOWN)
        val left = slideBit(GamepadButton.DPAD_LEFT)
        val right = slideBit(GamepadButton.DPAD_RIGHT)
        return when (sector) {
            0 -> right                       // E
            1 -> right or down               // SE
            2 -> down                        // S
            3 -> down or left                // SW
            4 -> left                        // W
            5 -> left or up                  // NW
            6 -> up                          // N
            else -> up or right              // NE
        }
    }

    /**
     * Ancrage souple du centre du stick : le centre rejoint le premier contact à au plus
     * [maxOffset] unités design (18.dp), fixe pour toute la prise.
     */
    fun softStickAnchor(first: Offset, center: Offset, maxOffset: Float): Offset {
        val dx = first.x - center.x
        val dy = first.y - center.y
        val dist = hypot(dx, dy)
        if (dist <= maxOffset) return first
        val clamped = maxOffset / dist
        return Offset(center.x + dx * clamped, center.y + dy * clamped)
    }
}

/**
 * État de glissé d'un seul pointerId. Les deltas de la dernière opération sont lus via
 * [addedMask] / [removedMask] / [triggerChanged] après [begin*] ou [move] — aucune
 * allocation par mouvement.
 */
class SlideChordState(val group: SlideGroup, val claimed: HitZone) {

    /** Boutons maintenus par ce pointeur (bit = 1 shl GamepadButton.ordinal), dpad inclus. */
    var heldMask: Int = 0
        private set

    /** Dernière valeur trigger émise (0f..1f). */
    var triggerValue: Float = 0f
        private set

    // Deltas de la dernière opération (remis à zéro à chaque appel).
    var addedMask: Int = 0
        private set
    var removedMask: Int = 0
        private set
    var triggerChanged: Boolean = false
        private set
    var triggerEntered: Boolean = false
        private set
    var triggerExited: Boolean = false
        private set

    private var triggerEngaged = false
    private var triggerLatched = false
    private var lastAnalog = 0f
    private var triggerRect: Rect? = null
    private var bumperRect: Rect? = null
    private var bumperButton: GamepadButton? = null

    /** Localise les zones du groupe (rect trigger + bumper) — appelé une fois au contact. */
    fun begin(zones: List<HitZone>) {
        if (group != SlideGroup.SHOULDER_LEFT && group != SlideGroup.SHOULDER_RIGHT) return
        val isLeft = group == SlideGroup.SHOULDER_LEFT
        for (zone in zones) {
            when (zone) {
                is HitZone.Trigger -> if (zone.isLeft == isLeft) triggerRect = zone.rect
                is HitZone.RectButton ->
                    if ((isLeft && zone.button == GamepadButton.LB) ||
                        (!isLeft && zone.button == GamepadButton.RB)
                    ) {
                        bumperRect = zone.rect
                        bumperButton = zone.button
                    }
                else -> Unit
            }
        }
    }

    /** Contact initial sur un bouton (pression immédiate). */
    fun beginButton(button: GamepadButton) {
        heldMask = heldMask or slideBit(button)
    }

    /** Contact initial sur un trigger : progression analogique bornée dans [0f, 1f]. */
    fun beginTrigger(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        triggerEngaged = true
        triggerLatched = false
        lastAnalog = clamped
        triggerValue = clamped
    }

    /** Contact initial sur le D-pad : masque du secteur touché. */
    fun beginDpad(mask: Int) {
        heldMask = mask
    }

    /** Mise à jour du glissement. Remplit les deltas ; aucune allocation. */
    fun move(
        p: Offset,
        zones: List<HitZone>,
        slideThreshold: Float = SLIDE_THRESHOLD,
    ) {
        addedMask = 0
        removedMask = 0
        triggerChanged = false
        triggerEntered = false
        triggerExited = false
        when (group) {
            SlideGroup.FACE, SlideGroup.MENU, SlideGroup.ARCADE -> {
                var mask = heldMask
                for (zone in zones) {
                    val zoneGroup = when (group) {
                        SlideGroup.ARCADE -> slideGroupOfArcade(zone)
                        else -> slideGroupOf(zone)
                    }
                    if (zoneGroup == group && SlideChord.insideSlide(zone, p, slideThreshold)) {
                        val button = when (zone) {
                            is HitZone.Button -> zone.button
                            is HitZone.RectButton -> zone.button
                            else -> null
                        }
                        if (button != null) mask = mask or slideBit(button)
                    }
                }
                addedMask = mask and heldMask.inv()
                heldMask = mask
            }
            SlideGroup.SHOULDER_LEFT, SlideGroup.SHOULDER_RIGHT -> {
                // Bumper (LB/RB/L1/R1) : cumul symétrique jusqu'au up, aucune sortie.
                val bRect = bumperRect
                val bButton = bumperButton
                val onBumper = bRect != null && bButton != null && bRect.contains(p)
                if (bButton != null && onBumper) {
                    val bit = slideBit(bButton)
                    if (heldMask and bit == 0) {
                        heldMask = heldMask or bit
                        addedMask = bit
                    }
                }
                // Trigger (LT/RT/L2/R2) :
                //  - entrée par glisse depuis bumper → 1.0 forcée et maintenue jusqu'au up/cancel.
                //  - contact initial sur trigger → suivi analogique borné dans [0f, 1f], maintenu
                //    même si le doigt glisse vers le bumper voisin ou sort du rectangle.
                //  - jamais remis à 0 pendant un move() (relâché uniquement au UP/CANCEL).
                val tRect = triggerRect
                if (tRect != null) {
                    val insideTrigger = tRect.contains(p)
                    if (insideTrigger && !triggerEngaged) {
                        triggerEngaged = true
                        triggerLatched = true
                        triggerValue = 1f
                        triggerChanged = true
                        triggerEntered = true
                    } else if (triggerEngaged && !triggerLatched && !onBumper) {
                        val nearTriggerX = p.x >= tRect.left - tRect.width * 0.5f &&
                            p.x <= tRect.right + tRect.width * 0.5f
                        if (insideTrigger || (nearTriggerX && p.y > tRect.bottom)) {
                            val progress = triggerProgress(p, tRect).coerceIn(0f, 1f)
                            if (abs(progress - lastAnalog) >= 0.03f) {
                                lastAnalog = progress
                                triggerValue = progress
                                triggerChanged = true
                            }
                        }
                    }
                }
            }
            SlideGroup.DPAD -> {
                val zone = claimed as? HitZone.Dpad ?: return
                val next = SlideChord.sectorMask(p, zone)
                addedMask = next and heldMask.inv()
                removedMask = heldMask and next.inv()
                heldMask = next
            }
        }
    }
}
