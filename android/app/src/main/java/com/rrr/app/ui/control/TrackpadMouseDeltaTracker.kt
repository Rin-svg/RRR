package com.rrr.app.ui.control

/**
 * Suivi 1:1 du doigt pour le pavé tactile :
 * - le delta vient **uniquement** de `position - previousPosition` du même pointerId
 *   (jamais d'une position d'origine ni d'un autre doigt) ;
 * - la toute première frame de contact est ignorée (delta = 0) ;
 * - tout passage à 2 doigts (scroll) ou changement de doigt réinitialise l'ancrage :
 *   la première frame du doigt restant après un scroll 2 doigts -> 1 doigt vaut aussi 0,
 *   ce qui supprime définitivement les sauts de curseur.
 *
 * Pure logique (aucune dépendance Compose) pour être testable directement en JVM.
 */
internal class TrackpadMouseDeltaTracker {
    private var activePointer: Any? = null
    private var hasAnchor: Boolean = false

    /** Ancre le pointeur actif au contact initial (sans produire de déplacement). */
    fun anchor(pointerId: Any) {
        activePointer = pointerId
        hasAnchor = true
    }

    /** Réinitialise le suivi (passage à 2 doigts, levée complète). */
    fun reset() {
        activePointer = null
        hasAnchor = false
    }

    /**
     * Résout une frame à un seul doigt.
     * Écrit (dx, dy) dans [out] et renvoie true si le mouvement doit être appliqué ;
     * renvoie false (out = 0, 0) pour la première frame d'un pointeur ou après un reset.
     */
    fun onSinglePointer(
        pointerId: Any,
        x: Float,
        y: Float,
        previousX: Float,
        previousY: Float,
        out: FloatArray,
    ): Boolean {
        if (!hasAnchor || activePointer != pointerId) {
            activePointer = pointerId
            hasAnchor = true
            out[0] = 0f
            out[1] = 0f
            return false
        }
        out[0] = x - previousX
        out[1] = y - previousY
        return true
    }
}
