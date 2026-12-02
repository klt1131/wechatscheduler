package com.dsh.wechatscheduler

import android.os.Bundle
import android.view.View
import android.widget.TimePicker
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.dsh.wechatscheduler.alarm.AlarmScheduler
import com.dsh.wechatscheduler.data.Task
import com.dsh.wechatscheduler.data.TaskStore
import com.dsh.wechatscheduler.service.SendForegroundService
import com.dsh.wechatscheduler.util.Perms
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Calendar

class TaskEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TASK_ID = "taskId"
    }

    private lateinit var store: TaskStore
    private var editingId: Long = -1L

    private lateinit var etContact: TextInputEditText
    private lateinit var etMessage: TextInputEditText
    private lateinit var layoutContact: TextInputLayout
    private lateinit var layoutMessage: TextInputLayout
    private lateinit var timePicker: TimePicker
    private lateinit var switchRepeat: MaterialSwitch
    private lateinit var tvOnceHint: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_task_edit)

        store = TaskStore(this)
        editingId = intent.getLongExtra(EXTRA_TASK_ID, -1L)

        etContact = findViewById(R.id.etContact)
        etMessage = findViewById(R.id.etMessage)
        layoutContact = findViewById(R.id.layoutContact)
        layoutMessage = findViewById(R.id.layoutMessage)
        timePicker = findViewById(R.id.timePicker)
        switchRepeat = findViewById(R.id.switchRepeat)
        tvOnceHint = findViewById(R.id.tvOnceHint)

        timePicker.setIs24HourView(true)

        val existing = if (editingId > 0) store.find(editingId) else null
        if (existing != null) {
            etContact.setText(existing.contact)
            etMessage.setText(existing.message)
            timePicker.hour = existing.hour
            timePicker.minute = existing.minute
            switchRepeat.isChecked = existing.repeatDaily
            findViewById<View>(R.id.btnDelete).visibility = View.VISIBLE
        } else {
            val cal = Calendar.getInstance()
            timePicker.hour = cal.get(Calendar.HOUR_OF_DAY)
            timePicker.minute = cal.get(Calendar.MINUTE)
            switchRepeat.isChecked = true
        }

        tvOnceHint.visibility = if (switchRepeat.isChecked) View.GONE else View.VISIBLE
        switchRepeat.setOnCheckedChangeListener { _, checked ->
            tvOnceHint.visibility = if (checked) View.GONE else View.VISIBLE
        }

        findViewById<View>(R.id.btnSave).setOnClickListener {
            val task = collect() ?: return@setOnClickListener
            AlarmScheduler.cancel(this, task.id)
            store.upsert(task)
            if (task.enabled) AlarmScheduler.schedule(this, task)
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<View>(R.id.btnTest).setOnClickListener {
            val task = collect() ?: return@setOnClickListener
            if (!Perms.isA11yEnabled(this)) {
                AlertDialog.Builder(this)
                    .setMessage("请先开启无障碍服务，否则无法自动操作微信。")
                    .setPositiveButton(R.string.go_settings) { _, _ -> Perms.openAccessibilitySettings(this) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                return@setOnClickListener
            }
            SendForegroundService.start(this, task)
            Toast.makeText(this, "已触发一次发送，请观察微信", Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<View>(R.id.btnDelete).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(R.string.confirm_delete)
                .setPositiveButton(R.string.confirm) { _, _ ->
                    AlarmScheduler.cancel(this, editingId)
                    store.delete(editingId)
                    finish()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun collect(): Task? {
        val contact = etContact.text?.toString()?.trim().orEmpty()
        val message = etMessage.text?.toString()?.trim().orEmpty()

        layoutContact.error = null
        layoutMessage.error = null

        if (contact.isEmpty()) {
            layoutContact.error = getString(R.string.need_contact)
            return null
        }
        if (message.isEmpty()) {
            layoutMessage.error = getString(R.string.need_message)
            return null
        }

        val repeat = switchRepeat.isChecked
        val hour = timePicker.hour
        val minute = timePicker.minute

        val onceMillis = if (repeat) 0L else {
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }.timeInMillis
        }

        return Task(
            id = if (editingId > 0) editingId else System.currentTimeMillis(),
            contact = contact,
            message = message,
            hour = hour,
            minute = minute,
            repeatDaily = repeat,
            oneShotAtMillis = onceMillis,
            enabled = if (editingId > 0) (store.find(editingId)?.enabled ?: true) else true
        )
    }
}