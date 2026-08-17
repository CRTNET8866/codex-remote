package com.codexremote.app

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.codexremote.app.databinding.ItemMessageBinding
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin

class MessageAdapter : RecyclerView.Adapter<MessageAdapter.VH>() {

    private val items = mutableListOf<MessageItem>()
    private var markwon: Markwon? = null

    fun submit(list: List<MessageItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(val binding: ItemMessageBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.tvRole.text = item.role
        b.tvRole.setTextColor(roleColor(item.type))
        b.tvMeta.text = item.meta
        b.tvMeta.isVisible = item.meta.isNotBlank()
        b.tvOutput.text = item.output
        b.tvOutput.isVisible = !item.output.isNullOrBlank()

        when (item.type) {
            "userMessage" -> {
                b.root.gravity = Gravity.END
                b.tvText.setBackgroundResource(R.drawable.bg_user_bubble)
                b.tvText.setTextColor(0xFFFFFFFF.toInt())
                b.tvRole.text = ""
                b.tvText.text = item.text
            }
            "agentMessage", "plan" -> {
                b.root.gravity = Gravity.START
                b.tvText.setBackgroundResource(R.drawable.bg_agent_bubble)
                b.tvText.setTextColor(0xFF1F2328.toInt())
                if (markwon == null) {
                    markwon = Markwon.builder(b.root.context).usePlugin(TablePlugin.create(b.root.context)).build()
                }
                markwon?.setMarkdown(b.tvText, item.text)
            }
            "reasoning", "commandExecution", "fileChange", "mcpToolCall",
            "dynamicToolCall", "webSearch", "subAgentActivity" -> {
                b.root.gravity = Gravity.START
                b.tvText.setBackgroundResource(R.drawable.bg_tool_bubble)
                b.tvText.setTextColor(0xFF1F2328.toInt())
                b.tvText.text = item.text
            }
            else -> {
                b.root.gravity = Gravity.START
                b.tvText.setBackgroundResource(0)
                b.tvText.setTextColor(0xFF6B7280.toInt())
                b.tvText.text = item.text
            }
        }
    }

    private fun roleColor(type: String): Int = when (type) {
        "userMessage" -> 0xFF10A37F.toInt()
        "agentMessage" -> 0xFF10A37F.toInt()
        "plan" -> 0xFFB45309.toInt()
        "commandExecution" -> 0xFF1D4ED8.toInt()
        "fileChange" -> 0xFF7C3AED.toInt()
        "mcpToolCall", "dynamicToolCall" -> 0xFF0F766E.toInt()
        "webSearch" -> 0xFF0369A1.toInt()
        else -> 0xFF6B7280.toInt()
    }
}
