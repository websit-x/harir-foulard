package com.recovery.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var listResults: ListView
    private lateinit var btnRecover: Button

    private var selectedRootDir: File? = null
    private val foundFiles = mutableListOf<File>()
    private val targetExtensions = setOf("jpg", "jpeg", "png", "webp", "mp4", "mkv", "mov", "3gp")

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            recoverFilesToTree(uri)
        } else {
            Toast.makeText(this, "لم يتم اختيار مجلد للحفظ", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        listResults = findViewById(R.id.listResults)
        btnRecover = findViewById(R.id.btnRecover)

        val btnPermission = findViewById<Button>(R.id.btnPermission)
        val btnInternal = findViewById<Button>(R.id.btnInternal)
        val btnSdCard = findViewById<Button>(R.id.btnSdCard)
        val btnScanCorner = findViewById<Button>(R.id.btnScanCorner)

        btnPermission.setOnClickListener { requestAllFilesPermission() }

        btnInternal.setOnClickListener {
            selectedRootDir = Environment.getExternalStorageDirectory()
            tvStatus.text = "المصدر المحدد: ذاكرة الهاتف (${selectedRootDir?.absolutePath})"
        }

        btnSdCard.setOnClickListener {
            val sdRoot = findSdCardRoot()
            if (sdRoot != null) {
                selectedRootDir = sdRoot
                tvStatus.text = "المصدر المحدد: بطاقة SD (${sdRoot.absolutePath})"
            } else {
                Toast.makeText(this, "لم يتم العثور على بطاقة SD خارجية", Toast.LENGTH_LONG).show()
            }
        }

        btnScanCorner.setOnClickListener {
            if (!hasAllFilesPermission()) {
                Toast.makeText(this, "امنح إذن الوصول لجميع الملفات أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val dir = selectedRootDir ?: Environment.getExternalStorageDirectory()
            startDeepScan(dir)
        }

        btnRecover.setOnClickListener {
            if (foundFiles.isEmpty()) return@setOnClickListener
            folderPicker.launch(null)
        }
    }

    private fun hasAllFilesPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    private fun requestAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }

    private fun findSdCardRoot(): File? {
        val dirs = getExternalFilesDirs(null)
        if (dirs.size > 1 && dirs[1] != null) {
            val path = dirs[1].absolutePath
            val idx = path.indexOf("/Android/")
            if (idx > 0) {
                return File(path.substring(0, idx))
            }
        }
        return null
    }

    private fun startDeepScan(root: File) {
        foundFiles.clear()
        btnRecover.isEnabled = false
        tvStatus.text = "جاري الفحص في وضع القراءة فقط..."

        thread {
            scanRecursively(root)
            runOnUiThread {
                val names = foundFiles.map { "${it.name} (${it.length() / 1024} KB)" }
                listResults.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
                tvStatus.text = "انتهى الفحص: تم العثور على ${foundFiles.size} ملف (مخفي/محذوف/كاش)"
                btnRecover.isEnabled = foundFiles.isNotEmpty()
            }
        }
    }

    private fun scanRecursively(dir: File) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.isDirectory) {
                scanRecursively(file)
            } else {
                val name = file.name.lowercase()
                val ext = file.extension.lowercase()
                val parentPath = file.parent?.lowercase() ?: ""

                val isHiddenOrTrashed =
                    name.startsWith(".") ||
                    name.startsWith(".trashed") ||
                    parentPath.contains(".trash") ||
                    parentPath.contains(".thumbnails") ||
                    parentPath.contains("cache") ||
                    parentPath.contains("recycle")

                if (isHiddenOrTrashed && ext in targetExtensions && file.length() > 10 * 1024) {
                    foundFiles.add(file)
                }
            }
        }
    }

    private fun recoverFilesToTree(treeUri: Uri) {
        val targetDir = DocumentFile.fromTreeUri(this, treeUri) ?: return
        val recoveryFolder = targetDir.createDirectory("Recovered_${System.currentTimeMillis()}") ?: targetDir
        tvStatus.text = "جاري نسخ الملفات بدون الكتابة فوق الأصل..."

        thread {
            var count = 0
            for (file in foundFiles) {
                try {
                    val mime = when (file.extension.lowercase()) {
                        "mp4", "mkv", "mov", "3gp" -> "video/*"
                        else -> "image/*"
                    }
                    val destFile = recoveryFolder.createFile(mime, "${count}_${file.name}") ?: continue
                    FileInputStream(file).use { input ->
                        contentResolver.openOutputStream(destFile.uri)?.use { output ->
                            input.copyTo(output)
                            count++
                        }
                    }
                } catch (_: Exception) {
                    // تجاهل الملفات غير القابلة للقراءة
                }
            }
            runOnUiThread {
                tvStatus.text = "تم استرجاع $count ملف بنجاح داخل المجلد الذي اخترته!"
                Toast.makeText(this, "تم الحفظ بأمان ($count ملف)", Toast.LENGTH_LONG).show()
            }
        }
    }
}
