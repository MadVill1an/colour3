package com.colouring.pagemaker.model

enum class CollectionType {
    LINKED_FOLDER,
    GOOGLE_PHOTOS_ALBUM
}

enum class LineBoldness(val radiusPx: Int, val label: String) {
    MEDIUM(1, "Medium"),
    BOLD(2, "Bold"),
    EXTRA_BOLD(3, "Extra Bold")
}

data class PhotoCollection(
    val id: String,
    val name: String,
    val type: CollectionType,
    val treeUriString: String? = null,
    val importedPhotoPaths: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

data class PhotoItem(
    val id: String,
    val displayName: String,
    val sourceUriString: String,
    val convertedOutputUriString: String? = null,
    val isLandscape: Boolean = false
)

data class AppSettings(
    val boldness: LineBoldness = LineBoldness.BOLD,
    val includePrintMargin: Boolean = true
)
