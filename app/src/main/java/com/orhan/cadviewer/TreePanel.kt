package com.orhan.cadviewer

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.Locale

/** Sol tarafta açılan montaj ağacı paneli. */
class TreePanel(context: Context, private val host: Host) : LinearLayout(context) {

    interface Host {
        fun currentTab(): ViewerTab?
        fun onNodeTap(nodeId: Int)
        fun onNodeLongPress(nodeId: Int, anchor: View)
        fun onNodeVisibilityToggle(nodeId: Int)
        fun onTreeClose()
    }

    private val d = resources.displayMetrics.density
    private val tr = Locale("tr", "TR")
    private val expanded = HashSet<Int>()
    private var rows: List<Int> = emptyList()
    private var query = ""
    private var model: CadModel? = null
    private val list = ListView(context)
    private val search = EditText(context)
    private val adapter = Adapter()

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.argb(242, 28, 31, 36))
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), (6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt())
        }
        search.hint = "Parça ara…"
        search.setTextColor(Color.WHITE)
        search.setHintTextColor(Color.GRAY)
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        search.isSingleLine = true
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim() ?: ""; refresh() }
        })
        header.addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val close = TextView(context).apply {
            text = "✕"; setTextColor(Color.WHITE); textSize = 20f
            setPadding((12 * d).toInt(), (4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
            setOnClickListener { host.onTreeClose() }
        }
        header.addView(close)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        list.adapter = adapter
        list.divider = null
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setModel(m: CadModel?) {
        model = m
        expanded.clear()
        if (m != null) {
            for (n in m.nodes) if (n.depth < 1 && n.children.isNotEmpty()) expanded.add(n.id)
        }
        refresh()
    }

    /** Bir düğümü görünür yap (üstlerini aç) */
    fun reveal(nodeId: Int) {
        val m = model ?: return
        var p = m.nodes[nodeId].parent
        while (p >= 0) { expanded.add(p); p = m.nodes[p].parent }
        refresh()
        val pos = rows.indexOf(nodeId)
        if (pos >= 0) list.setSelection(maxOf(0, pos - 3))
    }

    fun refresh() {
        val m = model
        if (m == null) { rows = emptyList(); adapter.notifyDataSetChanged(); return }
        val tab = host.currentTab()
        val out = ArrayList<Int>()
        if (query.isNotEmpty()) {
            val q = query.lowercase(tr)
            for (n in m.nodes) if (n.name.lowercase(tr).contains(q) && inScope(tab, n.id)) out.add(n.id)
        } else {
            val roots = if (tab != null && tab.rootNode >= 0) listOf(tab.rootNode) else m.nodes.filter { it.parent < 0 }.map { it.id }
            fun walk(id: Int) {
                out.add(id)
                if (expanded.contains(id)) for (c in m.nodes[id].children) walk(c)
            }
            roots.forEach { walk(it) }
        }
        rows = out
        adapter.notifyDataSetChanged()
    }

    private fun inScope(tab: ViewerTab?, nodeId: Int): Boolean {
        if (tab == null || tab.rootNode < 0) return true
        val m = model ?: return true
        var p = nodeId
        while (p >= 0) { if (p == tab.rootNode) return true; p = m.nodes[p].parent }
        return false
    }

    /** Düğümün altındaki örneklerin hepsi gizli mi? */
    private fun allHidden(tab: ViewerTab, nodeId: Int): Boolean {
        val insts = model?.instancesUnder(nodeId) ?: return false
        return insts.isNotEmpty() && insts.all { tab.hidden[it] }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = rows[p].toLong()

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val m = model!!
            val nodeId = rows[position]
            val n = m.nodes[nodeId]
            val row = (convert as? LinearLayout) ?: makeRow()
            val indent = row.getChildAt(0)
            val arrow = row.getChildAt(1) as TextView
            val eye = row.getChildAt(2) as TextView
            val name = row.getChildAt(3) as TextView
            val depth = if (query.isNotEmpty()) 0 else (n.depth - (host.currentTab()?.rootNode?.let { if (it >= 0) m.nodes[it].depth else 0 } ?: 0))
            indent.layoutParams = LayoutParams((depth * 14 * d).toInt(), 1)
            arrow.text = if (n.children.isEmpty()) "" else if (expanded.contains(nodeId)) "▾" else "▸"
            val tab = host.currentTab()
            val hidden = tab != null && allHidden(tab, nodeId)
            eye.text = if (hidden) "◌" else "●"
            eye.setTextColor(if (hidden) Color.GRAY else Color.rgb(120, 200, 255))
            val sel = tab != null && tab.selectedInstance >= 0 && m.instances[tab.selectedInstance].node == nodeId
            name.text = if (n.children.isNotEmpty()) "${n.name}  (${n.children.size})" else n.name
            name.setTextColor(if (hidden) Color.GRAY else if (sel) Color.rgb(255, 170, 70) else Color.WHITE)
            name.setTypeface(null, if (n.children.isNotEmpty()) Typeface.BOLD else Typeface.NORMAL)
            arrow.setOnClickListener {
                if (n.children.isNotEmpty()) {
                    if (!expanded.add(nodeId)) expanded.remove(nodeId)
                    refresh()
                }
            }
            eye.setOnClickListener { host.onNodeVisibilityToggle(nodeId); refresh() }
            name.setOnClickListener { host.onNodeTap(nodeId); notifyDataSetChanged() }
            name.setOnLongClickListener { host.onNodeLongPress(nodeId, it); true }
            return row
        }

        private fun makeRow(): LinearLayout {
            val r = LinearLayout(context)
            r.orientation = HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            r.minimumHeight = (40 * d).toInt()
            r.addView(View(context), LayoutParams(0, 1))
            r.addView(TextView(context).apply {
                setTextColor(Color.LTGRAY); textSize = 16f; gravity = Gravity.CENTER
            }, LayoutParams((30 * d).toInt(), (40 * d).toInt()))
            r.addView(TextView(context).apply {
                textSize = 14f; gravity = Gravity.CENTER
            }, LayoutParams((32 * d).toInt(), (40 * d).toInt()))
            r.addView(TextView(context).apply {
                textSize = 14f; isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(0, 0, (8 * d).toInt(), 0)
                gravity = Gravity.CENTER_VERTICAL
            }, LayoutParams(0, (40 * d).toInt(), 1f))
            return r
        }
    }
}
