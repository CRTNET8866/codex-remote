package com.codexremote.app

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.codexremote.app.databinding.ActivityFileBrowserBinding
import kotlinx.coroutines.launch

/**
 * 浏览电脑上的文件/目录（通过 app-server 的 fs/readDirectory）。
 * 默认第一层是“选择磁盘”（探测 C:–Z:），进入任意盘后可逐层浏览。
 */
class FileBrowserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFileBrowserBinding
    private var mode: String = "file"          // "file" | "dir"
    private var currentPath: String? = null    // null = 正在显示磁盘列表
    private var adapter: FsAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFileBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)

        mode = intent.getStringExtra("mode") ?: "file"

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.menu.clear()
        if (mode == "dir") {
            binding.toolbar.menu.add(0, 1, 0, "使用此目录").setOnMenuItemClickListener {
                returnResult(currentPath ?: "")
                true
            }
        }
        binding.recycler.layoutManager = LinearLayoutManager(this)
        adapter = FsAdapter { entry ->
            if (currentPath == null) {
                // 磁盘列表：进入磁盘
                currentPath = entry.fileName
                load(currentPath!!)
            } else if (entry.isDirectory) {
                val child = joinPath(currentPath!!, entry.fileName)
                currentPath = child
                load(child)
            } else if (mode == "file") {
                returnResult(childPath(entry.fileName))
            }
        }
        binding.recycler.adapter = adapter

        binding.tvPath.setOnClickListener { editPath() }
        loadDrives()
    }

    private fun childPath(name: String): String = joinPath(currentPath ?: "", name)

    private fun editPath() {
        val input = EditText(this).apply { setText(currentPath ?: "C:\\") }
        AlertDialog.Builder(this)
            .setTitle("输入路径")
            .setView(input)
            .setPositiveButton("打开") { _, _ ->
                val p = input.text?.toString()?.trim().orEmpty()
                if (p.isNotBlank()) { currentPath = p; load(p) }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun joinPath(parent: String, child: String): String {
        val sep = if (parent.endsWith("\\") || parent.endsWith("/")) "" else "\\"
        return parent + sep + child
    }

    /** 探测电脑上有哪些磁盘（C:–Z:） */
    private fun loadDrives() {
        currentPath = null
        binding.tvPath.text = "选择磁盘"
        val client = AppSession.client
        if (client == null) { Toast.makeText(this, "未连接", Toast.LENGTH_SHORT).show(); return }
        binding.tvPath.text = "正在探测磁盘…"
        lifecycleScope.launch {
            val api = CodexApi(client)
            val drives = mutableListOf<FsEntry>()
            for (c in 'A'..'Z') {
                val d = "$c:\\"
                try {
                    api.fsReadDirectory(d)
                    drives.add(FsEntry(d, true, false))
                } catch (e: Exception) { /* 磁盘不存在 */ }
            }
            adapter?.submit(drives)
            binding.tvPath.text = "选择磁盘（共 ${drives.size} 个）"
        }
    }

    private fun load(path: String) {
        binding.tvPath.text = path
        val client = AppSession.client
        if (client == null) { Toast.makeText(this, "未连接", Toast.LENGTH_SHORT).show(); return }
        lifecycleScope.launch {
            try {
                val entries = CodexApi(client).fsReadDirectory(path)
                adapter?.submit(entries)
            } catch (e: Exception) {
                Toast.makeText(this@FileBrowserActivity, e.message ?: "读取失败", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun returnResult(path: String) {
        setResult(RESULT_OK, Intent().putExtra("path", path))
        finish()
    }

    override fun onBackPressed() {
        if (currentPath == null) {
            super.onBackPressed()
            return
        }
        val p = currentPath!!
        if (isDriveRoot(p)) {
            loadDrives()
        } else {
            val parent = parentOf(p)
            if (parent != null) { currentPath = parent; load(parent) } else super.onBackPressed()
        }
    }

    private fun isDriveRoot(path: String): Boolean = path.length <= 3 && path.endsWith("\\") && path[1] == ':'

    private fun parentOf(path: String): String? {
        val p = path.trimEnd('\\', '/', ' ')
        if (p.length <= 3 && p.endsWith(":")) return null
        val idx = p.lastIndexOf('\\')
        val idx2 = p.lastIndexOf('/')
        val cut = maxOf(idx, idx2)
        if (cut <= 2) return p.substring(0, 3)  // 回到盘符根 C:\
        return p.substring(0, cut)
    }

    class FsAdapter(private val onClick: (FsEntry) -> Unit) : RecyclerView.Adapter<FsAdapter.VH>() {
        private val items = mutableListOf<FsEntry>()

        fun submit(list: List<FsEntry>) {
            items.clear()
            items.addAll(list.sortedBy { !it.isDirectory })
            notifyDataSetChanged()
        }

        class VH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            val name: TextView = root.getChildAt(0) as TextView
            val meta: TextView = root.getChildAt(1) as TextView
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val name = TextView(parent.context).apply {
                textSize = 15f
                setPadding(24, 20, 24, 4)
                setTextColor(0xFF1F2328.toInt())
            }
            val meta = TextView(parent.context).apply {
                textSize = 12f
                setPadding(24, 0, 24, 20)
                setTextColor(0xFF6B7280.toInt())
            }
            val root = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(name)
                addView(meta)
            }
            val vh = VH(root)
            root.setOnClickListener {
                val pos = vh.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onClick(items[pos])
            }
            return vh
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            holder.name.text = (if (e.isDirectory) "\uD83D\uDCC1 " else "\uD83D\uDCC4 ") + e.fileName
            holder.meta.text = if (e.isDirectory) "目录" else "文件"
        }
    }
}