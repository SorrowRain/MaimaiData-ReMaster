package dev.sorrowrain.starfold

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Keep the task rooted at AppActivity even when the launching alias is disabled. */
class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        (application as StarfoldApplication).appIconState.seedFromLauncher(intent.component?.className)
        // Only AppActivity's VIEW filter receives OAuth callbacks. Never forward caller data.
        startActivity(
            Intent(this, AppActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
