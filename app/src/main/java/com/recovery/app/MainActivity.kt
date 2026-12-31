package com.recovery.app

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.Size
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvSelectedInfo: TextView
    private lateinit var ivPreview: ImageView
    private lateinit var listResults: ListView
    private lateinit var btnRecover: Button
    private lateinit var btnDeletePermanent: Button

    private var selectedRootDir: File? = null
    private var selectedIndex: Int = -1
    private val foundFiles = mutableListOf<File>()
    private val targetExtensions = setOf("jpg", "jpeg", "png", "webp", "mp4", "mkv", "mov", "3gp")

    private val prefs by lazy {
        getSharedPreferences("saferecovery_prefs", Context.MODE_PRIVATE)
    }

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
        tvSelectedInfo = findViewById(R.id.tvSelectedInfo)
        ivPreview = findViewById(R.id.ivPreview)
        listResults = findViewById(R.id.listResults)
        btnRecover = findViewById(R.id.btnRecover)
        btnDeletePermanent = findViewById(R.id.btnDeletePermanent)

        val btnPermission = findViewById<Button>(R.id.btnPermission)
        val btnInternal = findViewById<Button>(R.id.btnInternal)
        val btnSdCard = findViewById<Button>(R.id.btnSdCard)
        val btnScanCorner = findViewById<Button>(R.id.btnScanCorner)

        btnPermission.setOnClickListener { requestAllFilesPermission() }

        btnInternal.setOnClickListener {
            selectedRootDir = Environment.getExternalStorageDirectory()
            tvStatus.text = "المصدر المحدد: ذاكرة الهاتف فقط (يمكنك اختيار مجلد DCIM مباشرة)"
        }

        btnSdCard.setOnClickListener {
            val sdRoot = findSdCardRoot()
            if (sdRoot != null) {
                selectedRootDir = sdRoot
                tvStatus.text = "المصدر المحدد: بطاقة SD (${sdRoot.absolutePath})"
            } else {
                Toast.makeText(this, "لا توجد بطاقة SD؛ تم ضبط الفحص على الهاتف", Toast.LENGTH_LONG).show()
                selectedRootDir = Environment.getExternalStorageDirectory()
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

        listResults.setOnItemClickListener { _, _, position, _ ->
            if (position in foundFiles.indices) {
                selectedIndex = position
                showPreview(foundFiles[position])
            }
        }

        btnDeletePermanent.setOnClickListener {
            if (selectedIndex !in foundFiles.indices) return@setOnClickListener
            val target = foundFiles[selectedIndex]
            AlertDialog.Builder(this)
                .setTitle("حذف نهائي")
                .setMessage("هل تريد حذف هذا الملف نهائياً ولن يظهر في الفحوصات القادمة؟\n${target.name}")
                .setPositiveButton("حذف") { _, _ ->
                    permanentlyDismissFile(target, selectedIndex)
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }

        btnRecover.setOnClickListener {
            if (foundFiles.isEmpty()) return@setOnClickListener
            folderPicker.launch(null)
        }
    }

    private fun getDismissedPaths(): MutableSet<String> {
        return (prefs.getStringSet("dismissed_paths", emptySet()) ?: emptySet()).toMutableSet()
    }

    private fun permanentlyDismissFile(file: File, index: Int) {
        val dismissed = getDismissedPaths()
        dismissed.add(file.absolutePath)
        prefs.edit().putStringSet("dismissed_paths", dismissed).apply()

        // محاولة حذف الملف فعلياً إذا كان قابلاً للحذف
        try {
            if (file.exists()) file.delete()
        } catch (_: Exception) {
        }

        foundFiles.removeAt(index)
        selectedIndex = -1
        ivPreview.setImageDrawable(null)
        tvSelectedInfo.text = "تم الحذف النهائي ولن يظهر مجدداً"
        btnDeletePermanent.isEnabled = false
        refreshListAdapter()
        tvStatus.text = "المتبقي في النتائج: ${foundFiles.size} ملف"
    }

    private fun showPreview(file: File) {
        tvSelectedInfo.text = "${file.name}\n${file.length() / 1024} KB"
        btnDeletePermanent.isEnabled = true

        val ext = file.extension.lowercase()
        thread {
            val bitmap = try {
                if (ext in setOf("mp4", "mkv", "mov", "3gp") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ThumbnailUtils.createVideoThumbnail(file, Size(400, 400), null)
                } else {
                    BitmapFactory.decodeFile(file.absolutePath)
                }
            } catch (_: Exception) {
                null
            }

            runOnUiThread {
                if (bitmap != null) {
                    ivPreview.setImageBitmap(bitmap)
                } else {
                    ivPreview.setImageDrawable(null)
                    tvSelectedInfo.text = "${file.name}\n(لا تتوفر معاينة بصرية)"
                }
            }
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
        val dismissed = getDismissedPaths()
        val freshResults = mutableListOf<File>()
        btnRecover.isEnabled = false
        btnDeletePermanent.isEnabled = false
        selectedIndex = -1
        ivPreview.setImageDrawable(null)
        tvSelectedInfo.text = "جاري الفحص..."
        tvStatus.text = "جاري الفحص الجديد (تجاهل المحذوف نهائياً)..."

        thread {
            scanRecursively(root, dismissed, freshResults)
            freshResults.sortByDescending { it.lastModified() }
            runOnUiThread {
                foundFiles.clear()
                foundFiles.addAll(freshResults)
                refreshListAdapter()
                tvStatus.text = "تم الفحص: ${foundFiles.size} ملف (الأحدث أولاً)"
                btnRecover.isEnabled = foundFiles.isNotEmpty()
            }
        }
    }

    private fun refreshListAdapter() {
        val names = foundFiles.map { "${it.name} (${it.length() / 1024} KB)" }
        listResults.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_activated_1, names)
    }

    private fun scanRecursively(dir: File, dismissed: Set<String>, out: MutableList<File>) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.isDirectory) {
                scanRecursively(file, dismissed, out)
            } else {
                if (file.absolutePath in dismissed) continue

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
                    out.add(file)
                }
            }
        }
    }

    private fun recoverFilesToTree(treeUri: Uri) {
        val targetDir = DocumentFile.fromTreeUri(this, treeUri) ?: return
        tvStatus.text = "جاري حفظ الملفات في المجلد المختار..."

        thread {
            var count = 0
            for (file in foundFiles) {
                try {
                    val mime = when (file.extension.lowercase()) {
                        "mp4", "mkv", "mov", "3gp" -> "video/*"
                        else -> "image/*"
                    }
                    val destFile = targetDir.createFile(mime, "rec_${count}_${file.name}") ?: continue
                    FileInputStream(file).use { input ->
                        contentResolver.openOutputStream(destFile.uri)?.use { output ->
                            input.copyTo(output)
                            count++
                        }
                    }
                } catch (_: Exception) {
                }
            }
            runOnUiThread {
                tvStatus.text = "تم حفظ $count ملف داخل المجلد الذي اخترته!"
                Toast.makeText(this, "تم الاسترجاع ($count ملف)", Toast.LENGTH_LONG).show()
            }
        }
    }
}
