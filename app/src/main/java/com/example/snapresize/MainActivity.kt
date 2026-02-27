package com.example.snapresize

import android.Manifest
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.snapresize.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var isRatioSelected = false
    private lateinit var inputFolderLauncher: ActivityResultLauncher<Uri?>
    private lateinit var outputFolderLauncher: ActivityResultLauncher<Uri?>

    private var inputFolderUri: Uri? = null
    private var outputFolderUri: Uri? = null

    private var selectedAspectWidth = 1
    private var selectedAspectHeight = 1

    private var processingJob: Job? = null
    private var isProcessing = false
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                Toast.makeText(this, "Permission denied", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionLauncher.launch(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            permissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        binding.btnStart.isEnabled = false
        setupAspectButtons()
        setupFolderPickers()
        setupStartButton()
    }

    private fun setupAspectButtons() {

        fun setRatio(w: Int, h: Int) {
            selectedAspectWidth = w
            selectedAspectHeight = h
            isRatioSelected = true
            binding.tvSelectedRatio.text = "Selected ratio: $w:$h"
            checkEnableStart()
        }

        binding.btnRatio11.setOnClickListener { setRatio(1, 1) }
        binding.btnRatio916.setOnClickListener { setRatio(9, 16) }
        binding.btnRatio169.setOnClickListener { setRatio(16, 9) }
    }
    private fun checkEnableStart() {
        binding.btnStart.isEnabled =
            inputFolderUri != null &&
                    outputFolderUri != null &&
                    isRatioSelected &&
                    !isProcessing
    }

    private fun setupFolderPickers() {

        inputFolderLauncher =
            registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                uri?.let {
                    contentResolver.takePersistableUriPermission(
                        it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    inputFolderUri = it
                    binding.tvInputFolder.text = it.path
                }
            }

        outputFolderLauncher =
            registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                uri?.let {
                    contentResolver.takePersistableUriPermission(
                        it,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                    outputFolderUri = it
                    binding.tvOutputFolder.text = it.path
                }
            }

        binding.btnInputFolder.setOnClickListener {
            if (!isProcessing) inputFolderLauncher.launch(null)
        }

        binding.btnOutputFolder.setOnClickListener {
            if (!isProcessing) outputFolderLauncher.launch(null)
        }
    }

    private fun setupStartButton() {

        binding.btnStart.setOnClickListener {

            if (isProcessing) return@setOnClickListener

            if (inputFolderUri == null || outputFolderUri == null) {
                Toast.makeText(this, "Select both folders", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val images = getImagesFromFolder(inputFolderUri!!)

            if (images.isEmpty()) {
                Toast.makeText(this, "No images found", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            startProcessing(images)
        }
    }

    private fun getImagesFromFolder(folderUri: Uri): List<Uri> {

        val imageUris = mutableListOf<Uri>()

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            folderUri, DocumentsContract.getTreeDocumentId(folderUri)
        )

        contentResolver.query(
            childrenUri, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ), null, null, null
        )?.use { cursor ->

            while (cursor.moveToNext()) {

                val documentId = cursor.getString(0)
                val mimeType = cursor.getString(1)

                if (mimeType.startsWith("image/")) {

                    val fileUri = DocumentsContract.buildDocumentUriUsingTree(
                        folderUri, documentId
                    )

                    imageUris.add(fileUri)
                }
            }
        }

        return imageUris
    }

    private fun startProcessing(uris: List<Uri>) {

        isProcessing = true
        setButtonsEnabled(false)

        val dialog = ProgressDialog(this)
        dialog.setTitle("Processing")
        dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
        dialog.max = uris.size
        dialog.progress = 0
        dialog.setCancelable(false)
        dialog.show()

        processingJob = lifecycleScope.launch(Dispatchers.IO) {

            for ((index, uri) in uris.withIndex()) {

                if (!isActive) break

                processSingleImage(uri)

                withContext(Dispatchers.Main) {
                    dialog.progress = index + 1
                }
            }

            withContext(Dispatchers.Main) {
                dialog.dismiss()
                isProcessing = false
                setButtonsEnabled(true)
                Toast.makeText(this@MainActivity, "Done", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun processSingleImage(uri: Uri) {
        try {

            val inputStream = contentResolver.openInputStream(uri) ?: return
            val originalBitmap = android.graphics.BitmapFactory.decodeStream(inputStream)
            inputStream.close()

            val originalWidth = originalBitmap.width
            val originalHeight = originalBitmap.height

            val targetRatio = selectedAspectWidth.toFloat() / selectedAspectHeight
            val originalRatio = originalWidth.toFloat() / originalHeight

            val newWidth: Int
            val newHeight: Int

            if (originalRatio > targetRatio) {
                newHeight = originalHeight
                newWidth = (originalHeight * targetRatio).toInt()
            } else {
                newWidth = originalWidth
                newHeight = (originalWidth / targetRatio).toInt()
            }

            val xOffset = (originalWidth - newWidth) / 2
            val yOffset = (originalHeight - newHeight) / 2

            val croppedBitmap = android.graphics.Bitmap.createBitmap(
                originalBitmap, xOffset, yOffset, newWidth, newHeight
            )

            saveBitmapToOutputFolder(croppedBitmap)

            originalBitmap.recycle()
            croppedBitmap.recycle()

        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun saveBitmapToOutputFolder(bitmap: android.graphics.Bitmap) {

        val folderUri = outputFolderUri ?: return

        val docFile =
            androidx.documentfile.provider.DocumentFile.fromTreeUri(this, folderUri) ?: return

        val newFile = docFile.createFile(
            "image/jpeg", "cropped_${System.currentTimeMillis()}"
        ) ?: return

        val outputStream = contentResolver.openOutputStream(newFile.uri) ?: return

        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, outputStream)

        outputStream.flush()
        outputStream.close()
    }

    private fun setButtonsEnabled(enabled: Boolean) {
        binding.btnInputFolder.isEnabled = enabled
        binding.btnOutputFolder.isEnabled = enabled
        binding.btnStart.isEnabled = enabled
        binding.btnRatio11.isEnabled = enabled
        binding.btnRatio916.isEnabled = enabled
        binding.btnRatio169.isEnabled = enabled
    }

    override fun onDestroy() {
        super.onDestroy()
        processingJob?.cancel()
    }
}