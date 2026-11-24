package com.coderwise.libs.sample.desktopmacos

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import com.coderwise.libs.sample.ui.SampleApp
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.darwin.NSObject

// Closing the last window ends the run loop's work but not the process, unless the delegate says so.
private class AppDelegate : NSObject(), NSApplicationDelegateProtocol {
    override fun applicationShouldTerminateAfterLastWindowClosed(sender: NSApplication): Boolean = true
}

// NSApplication.delegate is a weak reference: this keeps the delegate alive.
private val appDelegate = AppDelegate()

fun main() {
    val app = NSApplication.sharedApplication()
    app.delegate = appDelegate
    // A bare executable has no bundle to say it is an app: without this it gets no Dock icon,
    // no menu bar and does not come to the front.
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
    Window(title = "Coderwise Map View", size = DpSize(1000.dp, 700.dp)) {
        SampleApp()
    }
    app.activateIgnoringOtherApps(true)
    app.run()
}
