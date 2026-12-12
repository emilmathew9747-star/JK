package com.jarvis.assistant.ui.memory

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.databinding.ActivityMemoryBinding
import com.jarvis.assistant.memory.MemoryCategory
import com.jarvis.assistant.memory.MemoryEntry

class MemoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMemoryBinding
    private val memoryManager by lazy { JarvisApp.instance.memoryManager }
    private lateinit var adapter: MemoryAdapter
    private var currentSearchQuery: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMemoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.memoryRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        adapter = MemoryAdapter(
            onEdit = { showAddOrEditDialog(it) },
            onDelete = { entry ->
                memoryManager.deleteMemory(entry.id)
                refreshList()
            }
        )
        binding.rvMemories.layoutManager = LinearLayoutManager(this)
        binding.rvMemories.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.btnAddMemory.setOnClickListener { showAddOrEditDialog(null) }
        binding.btnClearShortTerm.setOnClickListener {
            memoryManager.shortTerm.clear()
            refreshList()
            Toast.makeText(this, "Short-term memory cleared", Toast.LENGTH_SHORT).show()
        }
        binding.btnClearAllMemory.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear All Memories?")
                .setMessage("This will permanently delete all short-term and long-term memories.")
                .setPositiveButton("Clear") { _, _ ->
                    memoryManager.clearAllMemories()
                    refreshList()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.etSearchMemory.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentSearchQuery = s?.toString()?.trim().orEmpty()
                refreshList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        refreshList()
    }

    private fun refreshList() {
        val shortSummary = memoryManager.shortTerm.buildContextSummary()
        binding.tvShortTermInfo.text = if (shortSummary.isBlank()) {
            "Short-term context: Empty"
        } else {
            "Short-term context:\n$shortSummary"
        }

        val items = if (currentSearchQuery.isBlank()) {
            memoryManager.getAllMemories()
        } else {
            memoryManager.searchMemories(currentSearchQuery)
        }
        adapter.submitList(items)
        binding.tvEmptyMemory.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showAddOrEditDialog(existing: MemoryEntry?) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MemoryActivity,
                android.R.layout.simple_spinner_dropdown_item,
                MemoryCategory.entries.map { it.label }
            )
            existing?.let { setSelection(it.category.ordinal) }
        }
        val etKey = EditText(this).apply {
            hint = "Key (e.g. favourite_song)"
            setText(existing?.key ?: "")
        }
        val etValue = EditText(this).apply {
            hint = "Value (never store passwords)"
            setText(existing?.value ?: "")
        }
        container.addView(spinner)
        container.addView(etKey)
        container.addView(etValue)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add Memory" else "Edit Memory")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val key = etKey.text.toString().trim()
                val value = etValue.text.toString().trim()
                val category = MemoryCategory.entries[spinner.selectedItemPosition]
                if (key.isEmpty() || value.isEmpty()) {
                    Toast.makeText(this, "Key and value are required", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (memoryManager.isSensitiveSecret(key) || memoryManager.isSensitiveSecret(value)) {
                    Toast.makeText(this, "Passwords and secrets cannot be saved", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (existing == null) {
                    memoryManager.saveMemory(key, value, category)
                } else {
                    memoryManager.updateMemory(existing.id, key, value, category)
                }
                refreshList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private class MemoryAdapter(
        private val onEdit: (MemoryEntry) -> Unit,
        private val onDelete: (MemoryEntry) -> Unit
    ) : RecyclerView.Adapter<MemoryAdapter.VH>() {

        private var items: List<MemoryEntry> = emptyList()

        fun submitList(list: List<MemoryEntry>) {
            items = list
            notifyDataSetChanged()
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvCategory: TextView = view.findViewById(R.id.tvCategory)
            val tvEncrypted: TextView = view.findViewById(R.id.tvEncryptedBadge)
            val tvKey: TextView = view.findViewById(R.id.tvMemKey)
            val tvValue: TextView = view.findViewById(R.id.tvMemValue)
            val btnEdit: TextView = view.findViewById(R.id.btnEditMem)
            val btnDelete: TextView = view.findViewById(R.id.btnDeleteMem)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_memory, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.tvCategory.text = item.category.label
            holder.tvEncrypted.visibility = if (item.isEncrypted) View.VISIBLE else View.GONE
            holder.tvKey.text = item.key
            holder.tvValue.text = item.value
            holder.btnEdit.setOnClickListener { onEdit(item) }
            holder.btnDelete.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
