package com.fahim.agent.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.fahim.agent.agent.AgentHub

/**
 * Thin AccessibilityService: the system binds it, we hand the instance to
 * AgentHub, which runs the agent brains, the cursor overlay and the
 * gesture injector from here. No camera, no foreground service needed.
 */
class AgentAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AgentHub.attach(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AgentHub.detach()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: the tree is pulled on demand by the agents.
    }

    override fun onDestroy() {
        AgentHub.detach()
        super.onDestroy()
    }
}
