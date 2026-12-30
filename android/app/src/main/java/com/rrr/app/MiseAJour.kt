package com.rrr.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

// Vérifie la dernière release GitHub et propose l'APK si une version plus récente existe.
object MiseAJour {
    private const val API = "https://api.github.com/repos/Rin-svg/RRR/releases/latest"
    @Volatile private var verificationEnCours = false

    fun verifier(activity: Activity) {
        if (verificationEnCours) return
        verificationEnCours = true
        thread {
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.connectTimeout = 5000
                c.readTimeout = 5000
                c.setRequestProperty("User-Agent", "RRR-Android")
                c.setRequestProperty("Accept", "application/vnd.github+json")
                val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val nouvelle = numero(json.getString("tag_name")) ?: return@thread
                val actuelle = numero(
                    activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: ""
                ) ?: return@thread
                if (!plusRecente(nouvelle, actuelle)) return@thread

                val assets = json.getJSONArray("assets")
                val lien = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.getString("name").endsWith(".apk") }
                    ?.getString("browser_download_url") ?: return@thread

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("Mise à jour disponible")
                        .setMessage("RRR ${nouvelle.joinToString(".")} est disponible. Pense aussi à mettre à jour le Compagnon sur ton PC.")
                        .setPositiveButton("Télécharger") { _, _ ->
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(lien)))
                        }
                        .setNegativeButton("Plus tard", null)
                        .show()
                }
            } catch (_: Exception) {
                // Pas d'Internet ou GitHub indisponible : l'application continue normalement.
            } finally {
                verificationEnCours = false
            }
        }
    }

    private fun numero(texte: String): List<Int>? =
        Regex("""\d+(\.\d+)+""").find(texte)?.value?.split(".")?.map { it.toInt() }

    private fun plusRecente(a: List<Int>, b: List<Int>): Boolean {
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}
