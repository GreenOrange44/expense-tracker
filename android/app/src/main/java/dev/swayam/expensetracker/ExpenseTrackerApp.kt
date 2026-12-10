package dev.swayam.expensetracker

import android.app.Application

/**
 * The OS creates this FIRST, every time it starts our process, for any reason:
 * tapping the icon, an SMS arriving (phase 2), a scheduled worker running.
 * Registered in AndroidManifest.xml via android:name.
 */
class ExpenseTrackerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Catch up on SMS the receiver may have missed. The important case is a force-stopped
        // app: Android delivers it no broadcasts until the user opens it, and opening it
        // starts this process, so this line runs. Why here and not in MainActivity:
        // this runs exactly once per process (rotation doesn't repeat it), and it also runs
        // when the OS starts us for an SMS or a worker. Repeats are harmless: the scan is
        // small and capture() drops anything already stored.
        container.ingestionScheduler.catchUpInbox()
    }
}
