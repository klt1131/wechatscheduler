package com.dsh.wechatscheduler.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.dsh.wechatscheduler.R
import com.dsh.wechatscheduler.data.Task
import com.google.android.material.materialswitch.MaterialSwitch

class TaskAdapter(
    private val onToggle: (Task, Boolean) -> Unit,
    private val onClick: (Task) -> Unit,
    private val onLongClick: (Task) -> Unit
) : RecyclerView.Adapter<TaskAdapter.VH>() {

    private val items = mutableListOf<Task>()

    fun submit(list: List<Task>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun size(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_task, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private val tvContact: TextView = itemView.findViewById(R.id.tvContact)
        private val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        private val tvPreview: TextView = itemView.findViewById(R.id.tvPreview)
        private val switch: MaterialSwitch = itemView.findViewById(R.id.switchEnabled)

        fun bind(task: Task) {
            tvContact.text = task.contact
            val ctx = itemView.context
            tvTime.text = if (task.repeatDaily) {
                ctx.getString(R.string.task_time_daily, task.timeLabel)
            } else {
                ctx.getString(R.string.task_time_once, task.timeLabel)
            }
            tvPreview.text = task.preview

            switch.setOnCheckedChangeListener(null)
            switch.isChecked = task.enabled
            switch.setOnCheckedChangeListener { _, isChecked -> onToggle(task, isChecked) }

            itemView.setOnClickListener { onClick(task) }
            itemView.setOnLongClickListener {
                onLongClick(task)
                true
            }
        }
    }
}