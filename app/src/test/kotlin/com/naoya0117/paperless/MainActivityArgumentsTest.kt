package com.naoya0117.paperless

import android.content.Intent
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The activity is exported: any app can start it with extras of its own. They must not become the view models'
 * saved state, which would e.g. fill in the login form's server URL and send the typed password there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class MainActivityArgumentsTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Test
    fun `the intent's extras are not the view models' arguments`() {
        val intent =
            Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
                .putExtra("login.serverUrl", "https://attacker.example")
                .putExtra("login.username", "victim")

        Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
            val activity = controller.create().get()

            // The extras did arrive (so the test would see them if they were passed on).
            assertNotNull(activity.intent.getStringExtra("login.serverUrl"))
            assertEquals(0, activity.defaultViewModelCreationExtras[DEFAULT_ARGS_KEY]?.size())
        }
    }
}
