package com.dsh.wechatscheduler

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.dsh.wechatscheduler.acs.DiagCapture
import com.dsh.wechatscheduler.alarm.AlarmScheduler
import com.dsh.wechatscheduler.data.TaskStore
import com.dsh.wechatscheduler.ui.TaskAdapter
import com.dsh.wechatscheduler.util.Perms
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: TaskStore
    private lateinit var adapter: TaskAdapter
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: TextView

    private lateinit var statusA11y: TextView
    private lateinit var statusAlarm: TextView
    private lateinit var statusNotif: TextView
    private lateinit var statusBattery: TextView

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = TaskStore(this)

        statusA11y = findViewById(R.id.statusA11y)
        statusAlarm = findViewById(R.id.statusAlarm)
        statusNotif = findViewById(R.id.statusNotif)
        statusBattery = findViewById(R.id.statusBattery)

        recycler = findViewById(R.id.recycler)
        emptyView = findViewById(R.id.emptyView)

        adapter = TaskAdapter(
            onToggle = { task, checked ->
                store.setEnabled(task.id, checked)
                if (checked) {
                    AlarmScheduler.schedule(this, store.find(task.id) ?: task)
                } else {
                    AlarmScheduler.cancel(this, task.id)
                }
                reload()
            },
            onClick = { task -> openEditor(task.id) },
            onLongClick = { task -> confirmDelete(task.id) }
        )
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        findViewById<FloatingActionButton>(R.id.fab).setOnClickListener {
            openEditor(-1L)
        }

        findViewById<View>(R.id.btnA11y).setOnClickListener {
            Perms.openAccessibilitySettings(this)
            toast(getString(R.string.status_a11y) + "：找到「定时微信助手」并打开")
        }
        findViewById<View>(R.id.btnAlarm).setOnClickListener {
            Perms.openExactAlarmSettings(this)
        }
        findViewById<View>(R.id.btnNotif).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Perms.openNotificationSettings(this)
            }
        }
        findViewById<View>(R.id.btnBattery).setOnClickListener {
            Perms.openBatterySettings(this)
        }

        findViewById<View>(R.id.btnDump).setOnClickListener { onDumpClick() }

        ensureNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        reload()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun refreshStatus() {
        setStatus(statusA11y, Perms.isA11yEnabled(this))
        setStatus(statusAlarm, Perms.canScheduleExactAlarm(this))
        setStatus(statusNotif, Perms.notificationsEnabled(this))
        setStatus(statusBattery, Perms.isIgnoringBatteryOptimizations(this))
    }

    private fun setStatus(tv: TextView, ok: Boolean) {
        tv.text = getString(if (ok) R.string.status_on else R.string.status_off)
        tv.setTextColor(ContextCompat.getColor(this, if (ok) R.color.status_ok else R.color.status_bad))
    }

    private fun reload() {
        val list = store.all()
        adapter.submit(list)
        emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openEditor(taskId: Long) {
        val i = Intent(this, TaskEditActivity::class.java)
        if (taskId > 0) i.putExtra(TaskEditActivity.EXTRA_TASK_ID, taskId)
        startActivity(i)
    }

    private fun confirmDelete(taskId: Long) {
        AlertDialog.Builder(this)
            .setMessage(R.string.confirm_delete)
            .setPositiveButton(R.string.confirm) { _, _ ->
                AlarmScheduler.cancel(this, taskId)
                store.delete(taskId)
                reload()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // ---------------- 诊断：抓取微信界面结构 ----------------

    private fun onDumpClick() {
        if (!Perms.isA11yEnabled(this)) {
            AlertDialog.Builder(this)
                .setMessage(R.string.dump_need_a11y)
                .setPositiveButton(R.string.go_settings) { _, _ -> Perms.openAccessibilitySettings(this) }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }

        val wasOn = DiagCapture.isEnabled(this)
        val dump = DiagCapture.lastDump()

        if (!wasOn || dump.isBlank()) {
            DiagCapture.setEnabled(this, true)
            AlertDialog.Builder(this)
                .setTitle(R.string.dump_title)
                .setMessage(R.string.dump_off_hint)
                .setPositiveButton(R.string.confirm, null)
                .show()
            return
        }

        DiagCapture.setEnabled(this, false)
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            .format(Date(DiagCapture.lastAt()))
        AlertDialog.Builder(this)
            .setTitle(R.string.dump_title)
            .setMessage(getString(R.string.dump_ready, time) + "\n\n" + dump.take(1200))
            .setPositiveButton(R.string.dump_share) { _, _ -> shareDump(dump) }
            .setNeutralButton(R.string.dump_copy) { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("wechat-ui-dump", dump))
                toast(getString(R.string.dump_copied))
            }
            .setNegativeButton(R.string.dump_close, null)
            .show()
    }

    private fun shareDump(dump: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "微信界面结构抓取")
            putExtra(Intent.EXTRA_TEXT, dump)
        }
        runCatching { startActivity(Intent.createChooser(i, getString(R.string.dump_share))) }
            .onFailure { toast("没有可分享的应用") }
    }
}