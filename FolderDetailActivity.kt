package com.colouring.pagemaker.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.colouring.pagemaker.R
import com.colouring.pagemaker.databinding.ActivityFolderDetailBinding
import com.colouring.pagemaker.model.CollectionType
import com.colouring.pagemaker.model.PhotoCollection
import com.colouring.pagemaker.model.PhotoItem
import com.colouring.pagemaker.processing.LineArtConverter
import com.colouring.pagemaker.storage.CollectionRepository
import com.colouring.pagemaker.storage.ExportHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class FolderDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_COLLECTION_ID = "extra_collection_id"
    }

    private lateinit var binding: ActivityFolderDetailBinding
    private lateinit var repository: CollectionRepository
    private var collection: PhotoCollection? = null
    private var photos: List<PhotoItem> = emptyList()
    private lateinit var adapter: PhotoGridAdapter
    private var isConverting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFolderDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = CollectionRepository(this)
        val collectionId = intent.getStringExtra(EXTRA_COLLECTION_ID)
        collection = repository.getCollections().find { it.id == collectionId }

        if (collection == null) {
            finish()
            return
        }

        binding.toolbar.title = collection!!.name
        binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = PhotoGridAdapter { photo ->
            val intent = Intent(this, PreviewActivity::class.java).apply {
                putExtra(PreviewActivity.EXTRA_SOURCE_URI, photo.sourceUriString)
                putExtra(PreviewActivity.EXTRA_EXISTING_OUTPUT_URI, photo.convertedOutputUriString)
                putExtra(PreviewActivity.EXTRA_COLLECTION_ID, collection!!.id)
                putExtra(PreviewActivity.EXTRA_PHOTO_KEY, photo.id)
                putExtra(PreviewActivity.EXTRA_FOLDER_NAME, collection!!.name)
                putExtra(PreviewActivity.EXTRA_FILE_NAME, photo.displayName)
            }
            startActivity(intent)
        }

        binding.recyclerPhotos.layoutManager = GridLayoutManager(this, 2)
        binding.recyclerPhotos.adapter = adapter

        binding.btnConvertAll.setOnClickListener {
            if (!isConverting) {
                convertAllPhotos()
            }
        }

        binding.btnExportPdf.setOnClickListener {
            exportAllToPdf()
        }
    }

    override fun onResume() {
        super.onResume()
        loadPhotos()
    }

    private fun loadPhotos() {
        val col = collection ?: return
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                if (col.type == CollectionType.LINKED_FOLDER && col.treeUriString != null) {
                    val treeUri = Uri.parse(col.treeUriString)
                    val dir = DocumentFile.fromTreeUri(this@FolderDetailActivity, treeUri)
                    dir?.listFiles()
                        ?.filter { it.isFile && (it.type?.startsWith("image/") == true) }
                        ?.sortedBy { it.name ?: "" }
                        ?.map { file ->
                            val uriStr = file.uri.toString()
                            val isLand = LineArtConverter.detectIsLandscape(this@FolderDetailActivity, file.uri)
                            PhotoItem(
                                id = uriStr,
                                displayName = file.name ?: "image.jpg",
                                sourceUriString = uriStr,
                                convertedOutputUriString = repository.getConvertedOutputUri(col.id, uriStr),
                                isLandscape = isLand
                            )
                        } ?: emptyList()
                } else {
                    col.importedPhotoPaths.mapIndexed { idx, pathUriStr ->
                        val uri = Uri.parse(pathUriStr)
                        val isLand = LineArtConverter.detectIsLandscape(this@FolderDetailActivity, uri)
                        PhotoItem(
                            id = pathUriStr,
                            displayName = "Photo_${idx + 1}.jpg",
                            sourceUriString = pathUriStr,
                            convertedOutputUriString = repository.getConvertedOutputUri(col.id, pathUriStr),
                            isLandscape = isLand
                        )
                    }
                }
            }
            photos = loaded
            adapter.submitList(photos)
            val convertedCount = photos.count { it.convertedOutputUriString != null }
            binding.textStatusSummary.text =
                "${photos.size} photo(s) • $convertedCount converted to A4 (300 DPI PNG in Pictures/ColouringPages)"
        }
    }

    private fun convertAllPhotos() {
        val col = collection ?: return
        if (photos.isEmpty()) {
            Toast.makeText(this, "No photos found in this folder.", Toast.LENGTH_SHORT).show()
            return
        }
        isConverting = true
        binding.btnConvertAll.isEnabled = false
        binding.progressBatch.visibility = View.VISIBLE
        binding.progressBatch.max = photos.size
        binding.progressBatch.progress = 0

        val settings = repository.getSettings()

        lifecycleScope.launch {
            var successCount = 0
            photos.forEachIndexed { index, item ->
                binding.textStatusSummary.text = "Converting ${index + 1} of ${photos.size}: ${item.displayName}..."
                val outUri = withContext(Dispatchers.IO) {
                    val bmp = LineArtConverter.convertToA4ColouringPage(
                        this@FolderDetailActivity,
                        Uri.parse(item.sourceUriString),
                        settings
                    )
                    if (bmp != null) {
                        val saved = ExportHelper.saveA4PngToGallery(
                            this@FolderDetailActivity,
                            bmp,
                            col.name,
                            item.displayName
                        )
                        bmp.recycle()
                        saved
                    } else null
                }

                if (outUri != null) {
                    repository.setConvertedOutputUri(col.id, item.id, outUri.toString())
                    successCount++
                }
                binding.progressBatch.progress = index + 1
            }

            isConverting = false
            binding.btnConvertAll.isEnabled = true
            binding.progressBatch.visibility = View.GONE
            Toast.makeText(
                this@FolderDetailActivity,
                "Saved $successCount A4 colouring page(s) to Pictures/ColouringPages/${col.name}",
                Toast.LENGTH_LONG
            ).show()
            loadPhotos()
        }
    }

    private fun exportAllToPdf() {
        val col = collection ?: return
        val convertedUris = photos.mapNotNull { it.convertedOutputUriString?.let { str -> Uri.parse(str) } }
        if (convertedUris.isEmpty()) {
            Toast.makeText(this, "Tap 'Convert All to A4' first to generate pages.", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            binding.textStatusSummary.text = "Creating multi-page A4 PDF..."
            val pdfUri = withContext(Dispatchers.IO) {
                ExportHelper.exportA4PdfBook(this@FolderDetailActivity, convertedUris, col.name)
            }
            if (pdfUri != null) {
                binding.textStatusSummary.text = "Saved A4 PDF to Documents/ColouringPages"
                val shareUri = if (pdfUri.scheme == "file") {
                    FileProvider.getUriForFile(
                        this@FolderDetailActivity,
                        "${packageName}.fileprovider",
                        File(pdfUri.path!!)
                    )
                } else pdfUri

                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Print or Share A4 Colouring Book PDF"))
            } else {
                Toast.makeText(this@FolderDetailActivity, "Could not create PDF.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private class PhotoGridAdapter(
        private val onClick: (PhotoItem) -> Unit
    ) : RecyclerView.Adapter<PhotoGridAdapter.VH>() {

        private var items: List<PhotoItem> = emptyList()

        fun submitList(list: List<PhotoItem>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_photo, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.displayName
            val orientationText = if (item.isLandscape) "A4 Landscape" else "A4 Portrait"
            holder.tag.text = if (item.convertedOutputUriString != null) {
                "$orientationText • Ready"
            } else {
                "$orientationText • Tap to preview"
            }
            holder.badge.visibility = if (item.convertedOutputUriString != null) View.VISIBLE else View.GONE

            // Load lightweight thumbnail
            val displayUri = item.convertedOutputUriString?.let { Uri.parse(it) } ?: Uri.parse(item.sourceUriString)
            try {
                holder.thumb.context.contentResolver.openInputStream(displayUri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = BitmapFactory.decodeStream(stream, null, opts)
                    holder.thumb.setImageBitmap(bmp)
                }
            } catch (_: Exception) {
                holder.thumb.setImageDrawable(null)
            }

            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.imgThumb)
            val badge: ImageView = view.findViewById(R.id.imgConvertedBadge)
            val title: TextView = view.findViewById(R.id.textPhotoTitle)
            val tag: TextView = view.findViewById(R.id.textOrientationTag)
        }
    }
}
