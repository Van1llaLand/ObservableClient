package ru.moonlightproject.dev.client

/** Holds the report waiting for an opportunity to open its results screen. */
internal class ReportLifecycle {
    private var pending: ReportIndex? = null

    fun arrived(report: ReportIndex, autoOpen: Boolean) {
        pending = report.takeIf { autoOpen && !it.isEmpty }
    }

    fun clear() {
        pending = null
    }

    fun shouldOpen(report: ReportIndex?, canOpen: Boolean, autoOpen: Boolean): Boolean {
        if (pending == null) return false
        if (!autoOpen || pending !== report) {
            clear()
            return false
        }
        if (!canOpen) return false
        clear()
        return true
    }
}
