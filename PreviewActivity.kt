package com.colouring.pagemaker.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.colouring.pagemaker.databinding.ActivityPreviewBinding
import com.colouring.pagemaker.processing.LineArtConverter
import com.colouring.pagemaker.storage.CollectionRepository
import com.colouring.pagemaker.storage.ExportHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PreviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SOURCE_URI = "extra_source_uri"
        const val EXTRA_EXISTING_OUTPUT_URI = "extra_existing_output_uri"
        const val EXTRA_COLLECTION_ID = "extra_collection_id"
        const val EXTRA_PHOTO_KEY = "extra_photo_key"
        const val EXTRA_FOLDER_NAME = "extra_folder_name"
        const val EXTRA_FILE_NAME = "extra_file_name"
    }

    private lateinit var binding: ActivityPreviewBinding
    private lateinit var repository: CollectionRepository
    private var generatedBitmap: Bitmap? = null
    private var originalBitmap: Bitmap? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = CollectionRepository(this)
        binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val sourceUriStr = intent.getStringExtra(EXTRA_SOURCE_URI) ?: run {
            finish()
            return
        }
        val sourceUri = Uri.parse(sourceUriStr)
        val collectionId = intent.getStringExtra(EXTRA_COLLECTION_ID)
        val photoKey = intent.getStringExtra(EXTRA_PHOTO_KEY)
        val folderName = intent.getStringExtra(EXTRA_FOLDER_NAME) ?: "ColouringPages"
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "page.jpg"

        binding.btnToggleOriginal.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    originalBitmap?.let { binding.imgPreview.setImageBitmap(it) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    generatedBitmap?.let { binding.imgPreview.setImageBitmap(it) }
                    true
                }
                else -> false
            }
        }

        binding.btnSaveAndShare.setOnClickListener {
            val bmp = generatedBitmap ?: return@setOnClickListener
            lifecycleScope.launch {
                val savedUri = withContext(Dispatchers.IO) {
                    ExportHelper.saveA4PngToGallery(
                        this@PreviewActivity,
                        bmp,
                        folderName,
                        fileName
                    )
                }
                if (savedUri != null) {
                    if (collectionId != null && photoKey != null) {
                        repository.setConvertedOutputUri(collectionId, photoKey, savedUri.toString())
                    }
                    Toast.makeText(
                        this@PreviewActivity,
                        "Saved high-res A4 PNG to Pictures/ColouringPages/$folderName",
                        Toast.LENGTH_SHORT
                    ).show()

                    val shareUri = if (savedUri.scheme == "file") {
                        FileProvider.getUriForFile(
                            this@PreviewActivity,
                            "${packageName}.fileprovider",
                            File(savedUri.path!!)
                        )
                    } else savedUri

                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Print or Share A4 Colouring Page"))
                }
            }
        }

        val settings = repository.getSettings()
        lifecycleScope.launch {
            val resultPair = withContext(Dispatchers.IO) {
                val orig = LineArtConverter.decodeOrientedBitmap(this@PreviewActivity, sourceUri, targetMaxSide = 1400)
                val lineArt = LineArtConverter.convertToA4ColouringPage(this@PreviewActivity, sourceUri, settings)
                Pair(orig, lineArt)
            }
            originalBitmap = resultPair.first
            generatedBitmap = resultPair.second
            binding.progressPreview.visibility = View.GONE

            val bmp = generatedBitmap
            if (bmp != null) {
                binding.imgPreview.setImageBitmap(bmp)
                val orient = if (bmp.width > bmp.height) "A4 Landscape" else "A4 Portrait"
                binding.textResolutionInfo.text = "$orient • ${bmp.width} × ${bmp.height} px (300 DPI)"
            } else {
                Toast.makeText(this@PreviewActivity, "Failed to process image.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
