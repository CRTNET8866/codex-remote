package com.codexremote.app

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.codexremote.app.databinding.ItemThreadBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ThreadListAdapter(
    private val onClick: (ThreadInfo) -> Unit
) : RecyclerView.Adapter<ThreadListAdapter.VH>() {

    private val items = mutableListOf<ThreadInfo>()

    fun submit(list: List<ThreadInfo>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(val binding: ItemThreadBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemThreadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = items[position]
        val b = holder.binding
        b.tvName.text = t.name.ifBlank { "(无标题)" }
        b.tvPreview.text = t.preview.ifBlank { "（空）" }
        b.tvStatus.text = statusText(t)
        b.tvTime.text = timeText(t.updatedAtMs)
        b.root.setOnClickListener { onClick(t) }
    }

    private fun statusText(t: ThreadInfo): String = when (t.status) {
        "active" -> {
            val flags = t.activeFlags.map {
                when (it) {
                    "waitingOnApproval" -> "待批准"
                    "waitingOnUserInput" -> "待输入"
                    else -> it
                }
            }
            if (flags.isEmpty()) "进行中" else "进行中·${flags.joinToString(",")}"
        }
        "idle" -> "空闲"
        "systemError" -> "出错"
        else -> "已完成"
    }

    private fun timeText(ms: Long): String {
        if (ms <= 0) return ""
        val diff = System.currentTimeMillis() - ms
        return when {
            diff < 60_000 -> "刚刚"
            diff < 3600_000 -> "${diff / 60_000} 分钟前"
            diff < 86_400_000 -> "${diff / 3600_000} 小时前"
            else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
        }
    }
}
