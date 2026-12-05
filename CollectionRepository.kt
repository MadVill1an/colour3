package com.colouring.pagemaker.storage

import android.content.Context
import android.net.Uri
import com.colouring.pagemaker.model.AppSettings
import com.colouring.pagemaker.model.CollectionType
import com.colouring.pagemaker.model.LineBoldness
import com.colouring.pagemaker.model.PhotoCollection
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class CollectionRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("colouring_page_maker_prefs", Context.MODE_PRIVATE)

    fun getSettings(): AppSettings {
        val boldnessName = prefs.getString("boldness", LineBoldness.BOLD.name) ?: LineBoldness.BOLD.name
        val boldness = runCatching { LineBoldness.valueOf(boldnessName) }.getOrDefault(LineBoldness.BOLD)
        val margin = prefs.getBoolean("include_margin", true)
        return AppSettings(boldness = boldness, includePrintMargin = margin)
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit()
            .putString("boldness", settings.boldness.name)
            .putBoolean("include_margin", settings.includePrintMargin)
            .apply()
    }

    fun getCollections(): List<PhotoCollection> {
        val raw = prefs.getString("collections_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<PhotoCollection>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val type = runCatching { CollectionType.valueOf(obj.getString("type")) }
                .getOrDefault(CollectionType.LINKED_FOLDER)
            val pathsArr = obj.optJSONArray("importedPhotoPaths") ?: JSONArray()
            val paths = mutableListOf<String>()
            for (j in 0 until pathsArr.length()) {
                paths.add(pathsArr.getString(j))
            }
            list.add(
                PhotoCollection(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    type = type,
                    treeUriString = obj.optString("treeUriString").takeIf { it.isNotEmpty() },
                    importedPhotoPaths = paths,
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }
        return list.sortedByDescending { it.createdAt }
    }

    fun addOrUpdateCollection(collection: PhotoCollection) {
        val current = getCollections().filterNot { it.id == collection.id }.toMutableList()
        current.add(0, collection)
        saveAllCollections(current)
    }

    fun deleteCollection(collectionId: String) {
        val target = getCollections().find { it.id == collectionId }
        if (target?.type == CollectionType.GOOGLE_PHOTOS_ALBUM) {
            val dir = File(context.filesDir, "collections/${target.id}")
            if (dir.exists()) dir.deleteRecursively()
        }
        val remaining = getCollections().filterNot { it.id == collectionId }
        saveAllCollections(remaining)
    }

    fun getConvertedOutputUri(collectionId: String, photoKey: String): String? {
        return prefs.getString("converted_${collectionId}_${photoKey.hashCode()}", null)
    }

    fun setConvertedOutputUri(collectionId: String, photoKey: String, outputUri: String) {
        prefs.edit()
            .putString("converted_${collectionId}_${photoKey.hashCode()}", outputUri)
            .apply()
    }

    fun copyUriToInternalCollection(collectionId: String, sourceUri: Uri, fileName: String): String? {
        return try {
            val dir = File(context.filesDir, "collections/$collectionId")
            if (!dir.exists()) dir.mkdirs()
            val destFile = File(dir, fileName)
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Uri.fromFile(destFile).toString()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun saveAllCollections(list: List<PhotoCollection>) {
        val arr = JSONArray()
        for (c in list) {
            val obj = JSONObject()
            obj.put("id", c.id)
            obj.put("name", c.name)
            obj.put("type", c.type.name)
            obj.put("treeUriString", c.treeUriString ?: "")
            val pathsArr = JSONArray()
            c.importedPhotoPaths.forEach { pathsArr.put(it) }
            obj.put("importedPhotoPaths", pathsArr)
            obj.put("createdAt", c.createdAt)
            arr.put(obj)
        }
        prefs.edit().putString("collections_json", arr.toString()).apply()
    }
}
