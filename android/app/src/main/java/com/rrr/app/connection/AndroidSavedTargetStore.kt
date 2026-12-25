package com.rrr.app.connection

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class AndroidSavedTargetStore(context: Context) : SavedTargetStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override suspend fun load(): List<Target> = withContext(Dispatchers.IO) {
        val encoded = preferences.getString(TARGETS_KEY, null) ?: return@withContext emptyList()
        val array = try {
            JSONArray(encoded)
        } catch (exception: org.json.JSONException) {
            throw IllegalStateException("Saved target list is malformed", exception)
        }
        List(array.length()) { index ->
            val item = array.optJSONObject(index)
                ?: throw IllegalStateException("Saved target entry is malformed")
            Target(
                name = item.requiredString("name"),
                address = item.requiredString("address"),
                companionId = item.optionalString("companionId"),
                networkAddress = item.optionalString("networkAddress"),
                bluetoothAddress = item.optionalString("bluetoothAddress"),
            )
        }
    }

    override suspend fun save(target: Target) = withContext(Dispatchers.IO) {
        if (target.isDemo) return@withContext
        val existing = loadWithoutContext()
        val identity = target.identityKey()
        val updated = (existing.filterNot { it.identityKey() == identity } + target)
            .takeLast(MAX_SAVED_TARGETS)
        val array = JSONArray()
        updated.forEach { saved ->
            array.put(
                JSONObject()
                    .put("name", saved.name)
                    .put("address", saved.address)
                    .put("companionId", saved.companionId)
                    .put("networkAddress", saved.networkAddress)
                    .put("bluetoothAddress", saved.bluetoothAddress),
            )
        }
        if (!preferences.edit().putString(TARGETS_KEY, array.toString()).commit()) {
            throw IOException("Could not save the connected PC")
        }
    }

    private fun loadWithoutContext(): List<Target> {
        val encoded = preferences.getString(TARGETS_KEY, null) ?: return emptyList()
        val array = try {
            JSONArray(encoded)
        } catch (exception: org.json.JSONException) {
            throw IllegalStateException("Saved target list is malformed", exception)
        }
        return List(array.length()) { index ->
            val item = array.optJSONObject(index)
                ?: throw IllegalStateException("Saved target entry is malformed")
            Target(
                name = item.requiredString("name"),
                address = item.requiredString("address"),
                companionId = item.optionalString("companionId"),
                networkAddress = item.optionalString("networkAddress"),
                bluetoothAddress = item.optionalString("bluetoothAddress"),
            )
        }
    }

    private fun Target.identityKey(): String =
        companionId?.takeIf(String::isNotBlank)?.lowercase() ?: address.lowercase()

    private fun JSONObject.requiredString(name: String): String =
        optString(name).takeIf(String::isNotBlank)
            ?: throw IllegalStateException("Saved target has no $name")

    private fun JSONObject.optionalString(name: String): String? =
        optString(name).takeIf { it.isNotBlank() && it != JSONObject.NULL.toString() }

    private companion object {
        const val PREFERENCES_NAME = "rrr_saved_targets"
        const val TARGETS_KEY = "targets"
        const val MAX_SAVED_TARGETS = 32
    }
}
