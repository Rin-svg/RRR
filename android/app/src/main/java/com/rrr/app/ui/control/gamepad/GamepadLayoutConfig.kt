package com.rrr.app.ui.control.gamepad

import android.content.Context
import androidx.core.content.edit
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import com.rrr.app.compatibility.Device
import com.rrr.app.emulation.GamepadButton

/**
 * Identifiants des seuls éléments personnalisables (déplacement + zoom 0.70x..1.50x)
 * sur les 3 profils de manette (Xbox, PS4, PS5).
 */
enum class GamepadControlId {
    LEFT_STICK,
    RIGHT_STICK,
    DPAD,
    FACE_CLUSTER,
    L1,
    L2,
    R1,
    R2,
    L3,
    R3,
    ARCADE_X,
    ARCADE_Y,
    ARCADE_RB,
    ARCADE_LB,
    ARCADE_A,
    ARCADE_B,
    ARCADE_RT,
    ARCADE_LT;

    fun label(device: Device): String = when (this) {
        LEFT_STICK -> if (device == Device.ARCADE) "Levier" else "Stick G"
        RIGHT_STICK -> "Stick D"
        DPAD -> "D-pad"
        FACE_CLUSTER -> if (device == Device.XBOX) "ABXY" else "△○✕□"
        L1 -> if (device == Device.XBOX) "LB" else "L1"
        L2 -> if (device == Device.XBOX) "LT" else "L2"
        R1 -> if (device == Device.XBOX) "RB" else "R1"
        R2 -> if (device == Device.XBOX) "RT" else "R2"
        L3 -> "L3"
        R3 -> "R3"
        ARCADE_X -> "X"
        ARCADE_Y -> "Y"
        ARCADE_RB -> "RB"
        ARCADE_LB -> "LB"
        ARCADE_A -> "A"
        ARCADE_B -> "B"
        ARCADE_RT -> "RT"
        ARCADE_LT -> "LT"
    }
}

/** Éléments éditables d'un profil : 10 contrôles classiques, ou levier + 8 boutons arcade. */
fun editableControlIdsFor(device: Device): Set<GamepadControlId> =
    if (device == Device.ARCADE) {
        setOf(
            GamepadControlId.LEFT_STICK,
            GamepadControlId.ARCADE_X,
            GamepadControlId.ARCADE_Y,
            GamepadControlId.ARCADE_RB,
            GamepadControlId.ARCADE_LB,
            GamepadControlId.ARCADE_A,
            GamepadControlId.ARCADE_B,
            GamepadControlId.ARCADE_RT,
            GamepadControlId.ARCADE_LT,
        )
    } else {
        setOf(
            GamepadControlId.LEFT_STICK,
            GamepadControlId.RIGHT_STICK,
            GamepadControlId.DPAD,
            GamepadControlId.FACE_CLUSTER,
            GamepadControlId.L1,
            GamepadControlId.L2,
            GamepadControlId.R1,
            GamepadControlId.R2,
            GamepadControlId.L3,
            GamepadControlId.R3,
        )
    }

/** Transformation locale (décalage en unités design + échelle uniforme autour du pivot). */
data class ControlTransform(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
) {
    val isIdentity: Boolean get() = offsetX == 0f && offsetY == 0f && scale == 1f

    /** Applique exactement la même transformation que [withControlTransform]. */
    fun applyToPoint(p: Offset, pivot: Offset): Offset = Offset(
        x = pivot.x + (p.x - pivot.x) * scale + offsetX,
        y = pivot.y + (p.y - pivot.y) * scale + offsetY,
    )

    fun applyToRect(rect: Rect, pivot: Offset): Rect = Rect(
        topLeft = applyToPoint(rect.topLeft, pivot),
        bottomRight = applyToPoint(rect.bottomRight, pivot),
    )

    companion object {
        const val MIN_SCALE = 0.70f
        const val MAX_SCALE = 1.50f
        val IDENTITY = ControlTransform()
    }
}

/** Pivot et emprise de référence d'un élément éditable en unités design. */
data class GamepadControlGeometry(
    val id: GamepadControlId,
    val pivot: Offset,
    val baseBounds: Rect,
)

/**
 * Configuration de disposition personnalisée par profil manette.
 * Pure Kotlin (aucune dépendance Android) afin d'être testable directement en JVM.
 */
data class GamepadLayoutConfig(
    val transforms: Map<GamepadControlId, ControlTransform> = emptyMap(),
) {
    fun transformOf(id: GamepadControlId): ControlTransform =
        transforms[id] ?: ControlTransform.IDENTITY

    fun withTransform(id: GamepadControlId, transform: ControlTransform): GamepadLayoutConfig {
        val normalized = transform.copy(
            scale = transform.scale.coerceIn(ControlTransform.MIN_SCALE, ControlTransform.MAX_SCALE),
        )
        return if (normalized.isIdentity) {
            copy(transforms = transforms - id)
        } else {
            copy(transforms = transforms + (id to normalized))
        }
    }

    fun reset(): GamepadLayoutConfig = EMPTY

    /** Redimensionne un élément via le contrôle de taille dédié (curseur / boutons - et +), sans pincement. */
    fun withScale(
        id: GamepadControlId,
        scale: Float,
        geometries: Map<GamepadControlId, GamepadControlGeometry>,
        viewport: GamepadViewport,
    ): GamepadLayoutConfig = withTransform(id, transformOf(id).copy(scale = scale))
        .clampToViewport(geometries, viewport)

    /** Incrémente (ou décrémente) l'échelle d'un élément, bornée à 0.70x..1.50x. */
    fun adjustScale(
        id: GamepadControlId,
        delta: Float,
        geometries: Map<GamepadControlId, GamepadControlGeometry>,
        viewport: GamepadViewport,
    ): GamepadLayoutConfig = withScale(id, transformOf(id).scale + delta, geometries, viewport)

    fun clampToViewport(
        geometries: Map<GamepadControlId, GamepadControlGeometry>,
        viewport: GamepadViewport,
        margin: Float = 8f,
    ): GamepadLayoutConfig {
        if (transforms.isEmpty()) return this
        val minX = viewport.designMinX + margin
        val maxX = viewport.designMaxX - margin
        val minY = viewport.designMinY + margin
        val maxY = viewport.designMaxY - margin
        val updated = LinkedHashMap<GamepadControlId, ControlTransform>()
        for ((id, transform) in transforms) {
            val geom = geometries[id] ?: continue
            val clamped = clampTransform(geom.baseBounds, geom.pivot, transform, minX, maxX, minY, maxY)
            if (!clamped.isIdentity) {
                updated[id] = clamped
            }
        }
        return GamepadLayoutConfig(updated)
    }

    /** Encodage compact et stable pour SharedPreferences (sans bibliothèque JSON). */
    fun encode(): String = transforms.entries
        .filter { !it.value.isIdentity }
        .joinToString(";") { (id, t) -> "${id.name}:${t.offsetX}:${t.offsetY}:${t.scale}" }

    companion object {
        val EMPTY = GamepadLayoutConfig()

        fun decode(raw: String?): GamepadLayoutConfig {
            if (raw.isNullOrBlank()) return EMPTY
            val map = LinkedHashMap<GamepadControlId, ControlTransform>()
            for (entry in raw.split(";")) {
                val parts = entry.split(":")
                if (parts.size != 4) continue
                val id = runCatching { GamepadControlId.valueOf(parts[0]) }.getOrNull() ?: continue
                val ox = parts[1].toFloatOrNull() ?: continue
                val oy = parts[2].toFloatOrNull() ?: continue
                val sc = parts[3].toFloatOrNull() ?: continue
                if (!ox.isFinite() || !oy.isFinite() || !sc.isFinite()) continue
                val transform = ControlTransform(
                    offsetX = ox,
                    offsetY = oy,
                    scale = sc.coerceIn(ControlTransform.MIN_SCALE, ControlTransform.MAX_SCALE),
                )
                if (!transform.isIdentity) {
                    map[id] = transform
                }
            }
            return GamepadLayoutConfig(map)
        }

        /** Borne décalage et échelle pour garder l'élément entièrement visible dans l'écran. */
        fun clampTransform(
            baseBounds: Rect,
            pivot: Offset,
            transform: ControlTransform,
            minX: Float,
            maxX: Float,
            minY: Float,
            maxY: Float,
        ): ControlTransform {
            val s = transform.scale.coerceIn(ControlTransform.MIN_SCALE, ControlTransform.MAX_SCALE)
            val scaledLeft = pivot.x + (baseBounds.left - pivot.x) * s
            val scaledRight = pivot.x + (baseBounds.right - pivot.x) * s
            val scaledTop = pivot.y + (baseBounds.top - pivot.y) * s
            val scaledBottom = pivot.y + (baseBounds.bottom - pivot.y) * s

            val loX = minX - scaledLeft
            val hiX = maxX - scaledRight
            val loY = minY - scaledTop
            val hiY = maxY - scaledBottom

            val clampedX = if (loX <= hiX) {
                transform.offsetX.coerceIn(loX, hiX)
            } else {
                (minX + maxX) * 0.5f - (scaledLeft + scaledRight) * 0.5f
            }
            val clampedY = if (loY <= hiY) {
                transform.offsetY.coerceIn(loY, hiY)
            } else {
                (minY + maxY) * 0.5f - (scaledTop + scaledBottom) * 0.5f
            }
            return ControlTransform(clampedX, clampedY, s)
        }
    }
}

/** Interface de persistance par profil manette (facilement simulable en test unitaire). */
interface GamepadLayoutStore {
    fun load(device: Device): GamepadLayoutConfig
    fun save(device: Device, config: GamepadLayoutConfig)
    fun reset(device: Device)
}

/** Persistance locale via SharedPreferences, isolée par profil (XBOX / PS4 / PS5). */
class SharedPrefsGamepadLayoutStore(
    context: Context,
    prefsName: String = PREFS_NAME,
) : GamepadLayoutStore {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun load(device: Device): GamepadLayoutConfig =
        GamepadLayoutConfig.decode(prefs.getString(keyFor(device), null))

    override fun save(device: Device, config: GamepadLayoutConfig) {
        val encoded = config.encode()
        prefs.edit {
            if (encoded.isEmpty()) remove(keyFor(device)) else putString(keyFor(device), encoded)
        }
    }

    override fun reset(device: Device) {
        prefs.edit { remove(keyFor(device)) }
    }

    companion object {
        const val PREFS_NAME = "rrr_gamepad_layout_prefs"
        fun keyFor(device: Device): String = "layout_${device.name.lowercase()}"
    }
}

/** Identifiant éditable associé à une HitZone, ou null si la zone reste fixe. */
fun controlIdOf(zone: HitZone, device: Device? = null): GamepadControlId? = when (zone) {
    is HitZone.Stick -> if (zone.isLeft) GamepadControlId.LEFT_STICK else GamepadControlId.RIGHT_STICK
    is HitZone.Dpad -> GamepadControlId.DPAD
    is HitZone.Button -> if (device == Device.ARCADE) {
        when (zone.button) {
            GamepadButton.X -> GamepadControlId.ARCADE_X
            GamepadButton.Y -> GamepadControlId.ARCADE_Y
            GamepadButton.RB -> GamepadControlId.ARCADE_RB
            GamepadButton.LB -> GamepadControlId.ARCADE_LB
            GamepadButton.A -> GamepadControlId.ARCADE_A
            GamepadButton.B -> GamepadControlId.ARCADE_B
            GamepadButton.RT -> GamepadControlId.ARCADE_RT
            GamepadButton.LT -> GamepadControlId.ARCADE_LT
            else -> null
        }
    } else {
        when (zone.button) {
            GamepadButton.A, GamepadButton.B, GamepadButton.X, GamepadButton.Y -> GamepadControlId.FACE_CLUSTER
            else -> null
        }
    }
    is HitZone.RectButton -> when (zone.button) {
        GamepadButton.LB -> GamepadControlId.L1
        GamepadButton.RB -> GamepadControlId.R1
        GamepadButton.LS -> GamepadControlId.L3
        GamepadButton.RS -> GamepadControlId.R3
        else -> null
    }
    is HitZone.Trigger -> if (zone.isLeft) GamepadControlId.L2 else GamepadControlId.R2
    is HitZone.OpenKeyboard,
    is HitZone.TogglePcMode,
    is HitZone.Customize,
    is HitZone.Disconnect,
    is HitZone.ToggleGameAudio,
    is HitZone.ToggleGameAudioRect,
    is HitZone.ToggleProfile,
    is HitZone.RedirectArcade -> null
}

/**
 * Construit les pivots et **emprises visuelles exactes** des 10 éléments éditables pour
 * que chaque cadre en pointillés épouse fidèlement le contour rendu (Xbox, PS4, PS5),
 * y compris après déplacement et zoom.
 */
fun buildVisualControlGeometries(
    device: Device,
    viewport: GamepadViewport,
): Map<GamepadControlId, GamepadControlGeometry> {
    val lw = viewport.wingSpread
    val rw = viewport.wingSpread
    fun circleBounds(center: Offset, radius: Float) =
        Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius)
    fun geom(id: GamepadControlId, bounds: Rect) =
        GamepadControlGeometry(id = id, pivot = bounds.center, baseBounds = bounds)

    val result = LinkedHashMap<GamepadControlId, GamepadControlGeometry>()
    when (device) {
        Device.ARCADE -> return buildArcadeControlGeometries()
        Device.XBOX -> {
            result[GamepadControlId.L2] = geom(GamepadControlId.L2, Rect(36f - lw, 26f, 148f - lw, 126f))
            result[GamepadControlId.L1] = geom(GamepadControlId.L1, Rect(158f - lw, 26f, 266f - lw, 108f))
            result[GamepadControlId.R1] = geom(GamepadControlId.R1, Rect(734f + rw, 26f, 842f + rw, 108f))
            result[GamepadControlId.R2] = geom(GamepadControlId.R2, Rect(852f + rw, 26f, 964f + rw, 126f))
            result[GamepadControlId.LEFT_STICK] = geom(GamepadControlId.LEFT_STICK, circleBounds(Offset(188f - lw * 0.85f, 224f), 78f))
            result[GamepadControlId.DPAD] = geom(GamepadControlId.DPAD, circleBounds(Offset(292f - lw * 0.45f, 378f), 78f))
            result[GamepadControlId.RIGHT_STICK] = geom(GamepadControlId.RIGHT_STICK, circleBounds(Offset(708f + rw * 0.45f, 378f), 78f))
            result[GamepadControlId.L3] = geom(GamepadControlId.L3, Rect(130f - lw * 0.85f - 34f, 370f, 130f - lw * 0.85f + 34f, 404f))
            result[GamepadControlId.R3] = geom(GamepadControlId.R3, Rect(868f + rw * 0.85f - 34f, 370f, 868f + rw * 0.85f + 34f, 404f))
            val faceCenter = Offset(842f + rw * 0.85f, 248f)
            result[GamepadControlId.FACE_CLUSTER] = geom(GamepadControlId.FACE_CLUSTER, circleBounds(faceCenter, 77f + 45f))
        }
        Device.PS5 -> {
            result[GamepadControlId.L2] = geom(GamepadControlId.L2, Rect(46f - lw, 44f, 158f - lw, 140f))
            result[GamepadControlId.L1] = geom(GamepadControlId.L1, Rect(168f - lw, 44f, 286f - lw, 116f))
            result[GamepadControlId.R1] = geom(GamepadControlId.R1, Rect(714f + rw, 44f, 832f + rw, 116f))
            result[GamepadControlId.R2] = geom(GamepadControlId.R2, Rect(842f + rw, 44f, 954f + rw, 140f))
            result[GamepadControlId.DPAD] = geom(GamepadControlId.DPAD, circleBounds(Offset(166f - lw, 280f), 96f))
            result[GamepadControlId.LEFT_STICK] = geom(GamepadControlId.LEFT_STICK, circleBounds(Offset(326f, 392f), 80f))
            result[GamepadControlId.RIGHT_STICK] = geom(GamepadControlId.RIGHT_STICK, circleBounds(Offset(674f, 392f), 80f))
            result[GamepadControlId.L3] = geom(GamepadControlId.L3, Rect(166f - lw - 34f, 436f, 166f - lw + 34f, 468f))
            result[GamepadControlId.R3] = geom(GamepadControlId.R3, Rect(834f + rw - 34f, 436f, 834f + rw + 34f, 468f))
            val faceCenter = Offset(846f + rw, 286f)
            result[GamepadControlId.FACE_CLUSTER] = geom(GamepadControlId.FACE_CLUSTER, circleBounds(faceCenter, 82f + 48f))
        }
        else -> { // PS4
            result[GamepadControlId.L2] = geom(GamepadControlId.L2, Rect(52f - lw, 46f, 158f - lw, 144f))
            result[GamepadControlId.L1] = geom(GamepadControlId.L1, Rect(170f - lw, 46f, 278f - lw, 122f))
            result[GamepadControlId.R1] = geom(GamepadControlId.R1, Rect(722f + rw, 46f, 830f + rw, 122f))
            result[GamepadControlId.R2] = geom(GamepadControlId.R2, Rect(842f + rw, 46f, 948f + rw, 144f))
            result[GamepadControlId.DPAD] = geom(GamepadControlId.DPAD, circleBounds(Offset(160f - lw, 284f), 100f))
            result[GamepadControlId.LEFT_STICK] = geom(GamepadControlId.LEFT_STICK, circleBounds(Offset(318f, 394f), 80f))
            result[GamepadControlId.RIGHT_STICK] = geom(GamepadControlId.RIGHT_STICK, circleBounds(Offset(682f, 394f), 80f))
            result[GamepadControlId.L3] = geom(GamepadControlId.L3, Rect(160f - lw - 34f, 436f, 160f - lw + 34f, 468f))
            result[GamepadControlId.R3] = geom(GamepadControlId.R3, Rect(840f + rw - 34f, 436f, 840f + rw + 34f, 468f))
            val faceCenter = Offset(846f + rw, 286f)
            result[GamepadControlId.FACE_CLUSTER] = geom(GamepadControlId.FACE_CLUSTER, circleBounds(faceCenter, 82f + 48f))
        }
    }
    return result
}

/**
 * État pur du mode « Personnaliser » :
 * - toucher un élément éditable le sélectionne immédiatement et démarre un déplacement à 1 doigt ;
 * - chaque mouvement applique le delta exact (position - position précédente), borné à l'écran ;
 * - le pincement à 2 doigts n'existe plus : le redimensionnement passe uniquement par le
 *   contrôle de taille dédié (curseur / boutons - et +) via [GamepadLayoutConfig.withScale].
 */
class GamepadEditGestureState {
    var selectedId: GamepadControlId? = null
        private set
    private var draggingId: GamepadControlId? = null
    private var lastPos: Offset? = null
    private var dragTransform: ControlTransform = ControlTransform.IDENTITY
    var isDirty: Boolean = false
        private set

    fun select(id: GamepadControlId?) {
        selectedId = id
        draggingId = null
        lastPos = null
    }

    fun onFirstPointerDown(
        designPos: Offset,
        geometries: Map<GamepadControlId, GamepadControlGeometry>,
        layout: GamepadLayoutConfig,
    ): GamepadControlId? {
        val picked = pickEditableControl(designPos, geometries, layout)
        if (picked != null) {
            selectedId = picked
            draggingId = picked
            lastPos = designPos
            dragTransform = layout.transformOf(picked)
        } else {
            draggingId = null
            lastPos = null
        }
        return selectedId
    }

    fun onPointersUpdate(
        activePositions: List<Offset>,
        geometries: Map<GamepadControlId, GamepadControlGeometry>,
        layout: GamepadLayoutConfig,
        viewport: GamepadViewport,
    ): GamepadLayoutConfig? {
        val dragId = draggingId ?: return null
        if (activePositions.size != 1) {
            // Plus de pincement : un doigt supplémentaire interrompt simplement le glissé.
            draggingId = null
            lastPos = null
            return null
        }
        val curPos = activePositions[0]
        val prevPos = lastPos
        if (prevPos == null) {
            lastPos = curPos
            return null
        }
        lastPos = curPos
        val delta = curPos - prevPos
        if (delta == Offset.Zero) return null
        val moved = dragTransform.copy(
            offsetX = dragTransform.offsetX + delta.x,
            offsetY = dragTransform.offsetY + delta.y,
        )
        val geom = geometries[dragId]
        val bounded = if (geom != null) {
            GamepadLayoutConfig.clampTransform(
                baseBounds = geom.baseBounds,
                pivot = geom.pivot,
                transform = moved,
                minX = viewport.designMinX + CLAMP_MARGIN,
                maxX = viewport.designMaxX - CLAMP_MARGIN,
                minY = viewport.designMinY + CLAMP_MARGIN,
                maxY = viewport.designMaxY - CLAMP_MARGIN,
            )
        } else {
            moved
        }
        if (bounded == dragTransform) return null
        dragTransform = bounded
        isDirty = true
        return layout.withTransform(dragId, bounded)
    }

    fun consumeDirty(): Boolean {
        val d = isDirty
        isDirty = false
        return d
    }

    companion object {
        private const val CLAMP_MARGIN = 8f
    }
}

/** Calcule les pivots et emprises de base des éléments éditables à partir des HitZones. */
fun buildControlGeometries(
    baseZones: List<HitZone>,
    device: Device? = null,
): Map<GamepadControlId, GamepadControlGeometry> {
    if (device == Device.ARCADE) {
        return buildArcadeControlGeometries()
    }
    val result = LinkedHashMap<GamepadControlId, GamepadControlGeometry>()
    val faceButtons = mutableListOf<HitZone.Button>()

    for (zone in baseZones) {
        val id = controlIdOf(zone, device) ?: continue
        when (zone) {
            is HitZone.Stick -> {
                val r = zone.radius
                result[id] = GamepadControlGeometry(
                    id = id,
                    pivot = zone.center,
                    baseBounds = Rect(zone.center.x - r, zone.center.y - r, zone.center.x + r, zone.center.y + r),
                )
            }
            is HitZone.Dpad -> {
                val r = zone.outerRadius
                result[id] = GamepadControlGeometry(
                    id = id,
                    pivot = zone.center,
                    baseBounds = Rect(zone.center.x - r, zone.center.y - r, zone.center.x + r, zone.center.y + r),
                )
            }
            is HitZone.RectButton -> {
                result[id] = GamepadControlGeometry(id = id, pivot = zone.rect.center, baseBounds = zone.rect)
            }
            is HitZone.Trigger -> {
                result[id] = GamepadControlGeometry(id = id, pivot = zone.rect.center, baseBounds = zone.rect)
            }
            is HitZone.Button -> {
                if (id == GamepadControlId.FACE_CLUSTER) faceButtons += zone
            }
            else -> Unit
        }
    }

    if (faceButtons.isNotEmpty()) {
        val avgX = faceButtons.map { it.center.x }.average().toFloat()
        val avgY = faceButtons.map { it.center.y }.average().toFloat()
        val left = faceButtons.minOf { it.center.x - it.radius }
        val top = faceButtons.minOf { it.center.y - it.radius }
        val right = faceButtons.maxOf { it.center.x + it.radius }
        val bottom = faceButtons.maxOf { it.center.y + it.radius }
        result[GamepadControlId.FACE_CLUSTER] = GamepadControlGeometry(
            id = GamepadControlId.FACE_CLUSTER,
            pivot = Offset(avgX, avgY),
            baseBounds = Rect(left, top, right, bottom),
        )
    }

    return result
}

/** Applique les décalages et échelles enregistrés aux HitZones (SlideChord et sticks inclus). */
fun applyLayoutToHitZones(
    baseZones: List<HitZone>,
    geometries: Map<GamepadControlId, GamepadControlGeometry>,
    layout: GamepadLayoutConfig,
    device: Device? = null,
): List<HitZone> {
    if (layout.transforms.isEmpty()) return baseZones
    return baseZones.map { zone ->
        val id = controlIdOf(zone, device) ?: return@map zone
        val geom = geometries[id] ?: return@map zone
        val t = layout.transformOf(id)
        if (t.isIdentity) return@map zone
        when (zone) {
            is HitZone.Stick -> zone.copy(
                center = t.applyToPoint(zone.center, geom.pivot),
                radius = zone.radius * t.scale,
            )
            is HitZone.Dpad -> zone.copy(
                center = t.applyToPoint(zone.center, geom.pivot),
                outerRadius = zone.outerRadius * t.scale,
                deadRadius = zone.deadRadius * t.scale,
            )
            is HitZone.Button -> zone.copy(
                center = t.applyToPoint(zone.center, geom.pivot),
                radius = zone.radius * t.scale,
            )
            is HitZone.RectButton -> zone.copy(
                rect = t.applyToRect(zone.rect, geom.pivot),
            )
            is HitZone.Trigger -> zone.copy(
                rect = t.applyToRect(zone.rect, geom.pivot),
            )
            else -> zone
        }
    }
}

/** Emprise transformée courante d'un élément éditable (pour sélection & surbrillance en mode édition). */
fun transformedBoundsOf(
    id: GamepadControlId,
    geometries: Map<GamepadControlId, GamepadControlGeometry>,
    layout: GamepadLayoutConfig,
): Rect? {
    val geom = geometries[id] ?: return null
    return layout.transformOf(id).applyToRect(geom.baseBounds, geom.pivot)
}

/** Trouve l'élément éditable touché en priorité (plus petite surface en cas de chevauchement). */
fun pickEditableControl(
    point: Offset,
    geometries: Map<GamepadControlId, GamepadControlGeometry>,
    layout: GamepadLayoutConfig,
    padding: Float = 6f,
): GamepadControlId? {
    var bestId: GamepadControlId? = null
    var bestArea = Float.MAX_VALUE
    for (id in geometries.keys) {
        val rect = transformedBoundsOf(id, geometries, layout) ?: continue
        if (point.x >= rect.left - padding && point.x <= rect.right + padding &&
            point.y >= rect.top - padding && point.y <= rect.bottom + padding
        ) {
            val area = rect.width * rect.height
            if (area < bestArea) {
                bestArea = area
                bestId = id
            }
        }
    }
    return bestId
}

/** Applique exactement la même transformation visuelle que [ControlTransform.applyToPoint] / [ControlTransform.applyToRect]. */
inline fun DrawScope.withControlTransform(
    pivot: Offset,
    transform: ControlTransform,
    block: DrawScope.() -> Unit,
) {
    if (transform.isIdentity) {
        block()
        return
    }
    withTransform({
        translate(left = transform.offsetX, top = transform.offsetY)
        scale(scaleX = transform.scale, scaleY = transform.scale, pivot = pivot)
    }, block)
}

/** Enveloppe le dessin d'un élément éditable en lisant son pivot depuis la même table que les HitZones. */
inline fun DrawScope.drawEditableControl(
    id: GamepadControlId,
    geometries: Map<GamepadControlId, GamepadControlGeometry>,
    layout: GamepadLayoutConfig,
    block: DrawScope.() -> Unit,
) {
    val transform = layout.transformOf(id)
    val pivot = geometries[id]?.pivot
    if (transform.isIdentity || pivot == null) {
        block()
        return
    }
    withControlTransform(pivot, transform, block)
}
