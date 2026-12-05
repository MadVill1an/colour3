package com.colouring.pagemaker.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.colouring.pagemaker.R
import com.colouring.pagemaker.databinding.ActivityMainBinding
import com.colouring.pagemaker.model.CollectionType
import com.colouring.pagemaker.model.LineBoldness
import com.colouring.pagemaker.model.PhotoCollection
import com.colouring.pagemaker.storage.CollectionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: CollectionRepository
    private lateinit var adapter: CollectionAdapter
    private var pendingCameraUri: Uri? = null

    private val openFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            val docFile = DocumentFile.fromTreeUri(this, uri)
            val folderName = docFile?.name ?: "Linked Folder"
            val collection = PhotoCollection(
                id = UUID.randomUUID().toString(),
                name = folderName,
                type = CollectionType.LINKED_FOLDER,
                treeUriString = uri.toString()
            )
            repository.addOrUpdateCollection(collection)
            refreshCollections()
            openFolderDetail(collection)
        }
    }

    private val pickGooglePhotosLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(100)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            promptForAlbumNameAndImport(uris)
        }
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            val intent = Intent(this, PreviewActivity::class.java).apply {
                putExtra(PreviewActivity.EXTRA_SOURCE_URI, uri.toString())
                putExtra(PreviewActivity.EXTRA_FOLDER_NAME, "Camera_Captures")
                putExtra(PreviewActivity.EXTRA_FILE_NAME, "Camera_${System.currentTimeMillis()}.jpg")
            }
            startActivity(intent)
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) launchCamera()
        else Toast.makeText(this, "Camera permission is required to take a photo.", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = CollectionRepository(this)
        setupSettingsUi()
        setupRecyclerView()

        binding.btnLinkFolder.setOnClickListener {
            openFolderLauncher.launch(null)
        }

        binding.btnPickGooglePhotos.setOnClickListener {
            pickGooglePhotosLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }

        binding.btnTakePhoto.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                launchCamera()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshCollections()
    }

    private fun setupSettingsUi() {
        val current = repository.getSettings()
        when (current.boldness) {
            LineBoldness.MEDIUM -> binding.chipThin.isChecked = true
            LineBoldness.BOLD -> binding.chipBold.isChecked = true
            LineBoldness.EXTRA_BOLD -> binding.chipExtraBold.isChecked = true
        }
        binding.switchMargin.isChecked = current.includePrintMargin

        binding.chipGroupBoldness.setOnCheckedStateChangeListener { _, checkedIds ->
            val boldness = when (checkedIds.firstOrNull()) {
                R.id.chipThin -> LineBoldness.MEDIUM
                R.id.chipExtraBold -> LineBoldness.EXTRA_BOLD
                else -> LineBoldness.BOLD
            }
            val updated = repository.getSettings().copy(boldness = boldness)
            repository.saveSettings(updated)
        }

        binding.switchMargin.setOnCheckedChangeListener { _, isChecked ->
            val updated = repository.getSettings().copy(includePrintMargin = isChecked)
            repository.saveSettings(updated)
        }
    }

    private fun setupRecyclerView() {
        adapter = CollectionAdapter(
            onClick = { collection -> openFolderDetail(collection) },
            onDelete = { collection ->
                AlertDialog.Builder(this)
                    .setTitle("Remove Folder")
                    .setMessage("Remove '${collection.name}' from the app? (Your original photos will not be deleted.)")
                    .setPositiveButton("Remove") { _, _ ->
                        repository.deleteCollection(collection.id)
                        refreshCollections()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
        binding.recyclerCollections.layoutManager = LinearLayoutManager(this)
        binding.recyclerCollections.adapter = adapter
    }

    private fun refreshCollections() {
        val list = repository.getCollections()
        adapter.submitList(list)
        binding.textEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun promptForAlbumNameAndImport(uris: List<Uri>) {
        val defaultName = "Google Photos " + SimpleDateFormat("dd MMM", Locale.getDefault()).format(Date())
        val input = EditText(this).apply {
            setText(defaultName)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Name This Photo Folder")
            .setMessage("Selected ${uris.size} photo(s) from Google Photos / Gallery.")
            .setView(input)
            .setPositiveButton("Create Folder") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { defaultName }
                val collectionId = UUID.randomUUID().toString()
                lifecycleScope.launch {
                    val savedPaths = withContext(Dispatchers.IO) {
                        uris.mapIndexedNotNull { idx, uri ->
                            repository.copyUriToInternalCollection(
                                collectionId,
                                uri,
                                "photo_${idx + 1}.jpg"
                            )
                        }
                    }
                    val collection = PhotoCollection(
                        id = collectionId,
                        name = name,
                        type = CollectionType.GOOGLE_PHOTOS_ALBUM,
                        importedPhotoPaths = savedPaths
                    )
                    repository.addOrUpdateCollection(collection)
                    refreshCollections()
                    openFolderDetail(collection)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun launchCamera() {
        val cacheDir = File(cacheDir, "camera").apply { mkdirs() }
        val photoFile = File(cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
        pendingCameraUri = uri
        takePictureLauncher.launch(uri)
    }

    private fun openFolderDetail(collection: PhotoCollection) {
        val intent = Intent(this, FolderDetailActivity::class.java).apply {
            putExtra(FolderDetailActivity.EXTRA_COLLECTION_ID, collection.id)
        }
        startActivity(intent)
    }

    private class CollectionAdapter(
        private val onClick: (PhotoCollection) -> Unit,
        private val onDelete: (PhotoCollection) -> Unit
    ) : RecyclerView.Adapter<CollectionAdapter.VH>() {

        private var items: List<PhotoCollection> = emptyList()

        fun submitList(newItems: List<PhotoCollection>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_collection, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.name
            if (item.type == CollectionType.LINKED_FOLDER) {
                holder.icon.setImageResource(R.drawable.ic_folder)
                holder.subtitle.text = "Linked Device Folder • Tap to open & convert"
            } else {
                holder.icon.setImageResource(R.drawable.ic_photo_library)
                holder.subtitle.text = "Google Photos Selection • ${item.importedPhotoPaths.size} photo(s)"
            }
            holder.itemView.setOnClickListener { onClick(item) }
            holder.deleteBtn.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.imgTypeIcon)
            val title: TextView = view.findViewById(R.id.textFolderName)
            val subtitle: TextView = view.findViewById(R.id.textFolderSubtitle)
            val deleteBtn: ImageButton = view.findViewById(R.id.btnDeleteCollection)
        }
    }
}
