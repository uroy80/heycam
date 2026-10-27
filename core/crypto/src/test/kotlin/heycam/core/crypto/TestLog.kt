package heycam.core.crypto

import heycam.core.common.HeycamLog

/** [HeycamLog] that keeps every line, so a test can check what was logged (and that no key was). */
internal class TestLog : HeycamLog {
    val lines = mutableListOf<String>()

    override fun d(tag: String, message: String) {
        lines += message
    }

    override fun w(tag: String, message: String, error: Throwable?) {
        lines += "$message ${error?.message}"
    }

    override fun e(tag: String, message: String, error: Throwable?) {
        lines += "$message ${error?.message}"
    }
}
