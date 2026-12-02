package com.dsh.wechatscheduler.acs

/** 一次待执行的发送任务（内存态，进程内传递）。 */
data class SendJob(val contact: String, val message: String)

/**
 * 前台服务与无障碍服务之间的信箱。
 * 前台服务写入 [job]，无障碍服务轮询读取并执行，结束时调用 [finish]。
 */
object AutomationBus {

    @Volatile
    var job: SendJob? = null

    @Volatile
    var onFinished: ((Boolean, String) -> Unit)? = null

    fun begin(job: SendJob, callback: (Boolean, String) -> Unit) {
        this.job = job
        this.onFinished = callback
    }

    fun finish(ok: Boolean, message: String) {
        val cb = onFinished
        job = null
        onFinished = null
        cb?.invoke(ok, message)
    }

    fun clear() {
        job = null
        onFinished = null
    }
}

/** 无障碍服务实例桥，便于前台服务主动唤起轮询。 */
object A11yBridge {
    @Volatile
    var service: WeChatAutomationService? = null
}