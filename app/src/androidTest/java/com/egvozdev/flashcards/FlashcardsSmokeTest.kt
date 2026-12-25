package com.egvozdev.flashcards

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.ViewAssertion
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.egvozdev.flashcards.data.FlashcardDatabase
import com.egvozdev.flashcards.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.Matcher
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end smoke test for the main learning flow:
 * create a set, import cards from Google Drive, flip cards, toggle the side order,
 * mark a card as learned, and verify it appears in the learned list.
 */
@RunWith(AndroidJUnit4::class)
class FlashcardsSmokeTest {

    private val targetContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetTestState() {
        val context = targetContext

        // The scenario expects sequential order. Keep the user's language preference.
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString("order_mode", "SEQUENTIAL")
            .apply()
        context.getSharedPreferences("flashcards_prefs", Context.MODE_PRIVATE)
            .edit()
            .putInt("last_card_idx", 0)
            .apply()

        // Remove a set left over from a previous run so "tst" is always freshly created.
        runBlocking {
            val dao = FlashcardDatabase.getDatabase(context).flashcardDao()
            val existingSets = dao.getAllSets()
            val testSet = existingSets.firstOrNull { it.name == TEST_SET_NAME }
            if (testSet != null) {
                dao.deleteCardsBySetId(testSet.id)
                dao.deleteSetById(testSet.id)
                if (testSet.isActive) {
                    val fallback = dao.getAllSets().firstOrNull()
                    if (fallback != null) {
                        dao.getAllSets().forEach { dao.updateSetActive(it.id, it.id == fallback.id) }
                    }
                }
            }
        }
    }

    @Test
    fun smoke_createSet_import_switchOrder_markLearned_showLearned() {
        ActivityScenario.launch(MainActivity::class.java).use {
            // 1. Create a new card set named "tst".
            waitForView(withId(R.id.btnAddSet))
            onView(withId(R.id.btnAddSet)).perform(click())
            onView(isAssignableFrom(EditText::class.java)).perform(replaceText(TEST_SET_NAME))
            onView(withId(android.R.id.button1)).perform(click())

            // 2. Switch to the new set.
            waitForView(withText(TEST_SET_NAME))
            onView(allOf(withText(TEST_SET_NAME), isAssignableFrom(Button::class.java))).perform(click())
            waitForActiveSet(TEST_SET_NAME)

            // 3. Import the cards from Google Drive into the active set.
            waitForView(withId(R.id.btnDownload))
            onView(withId(R.id.btnDownload)).perform(click())
            onView(isAssignableFrom(EditText::class.java)).perform(replaceText(DRIVE_LINK))
            onView(withId(android.R.id.button1)).perform(click())

            waitForImportResult(IMPORT_TIMEOUT_MS)
            onView(withId(android.R.id.button1)).perform(click())

            // First card starts with the German side.
            waitForCardText("Na gut", 15_000)

            // 4. Tap the right side of the card: flip to Russian.
            clickRightSideOfCard()
            waitForCardText("хорошо")

            // 5. Tap the right side again: both sides seen, advance to the next card (German).
            clickRightSideOfCard()
            waitForCardText("Einmal")

            // 6. Change side order: now the Russian side is shown first for the current card.
            onView(withId(R.id.btnSwitchSide)).perform(click())
            waitForCardText("однажды")

            // 7. Mark the current card as learned: the next card appears.
            onView(withId(R.id.btnLearned)).perform(click())
            waitForCardText("поэтому")

            // Wait until the optimistic learned state is persisted before opening the learned list.
            waitUntil(10_000, "learned card to be persisted") {
                learnedCardsInTestSet() >= 1
            }

            // 8. Show learned cards: the card marked as learned appears.
            onView(withId(R.id.btnShowLearned)).perform(click())
            waitForCardText("однажды")
        }
    }

    private fun learnedCardsInTestSet(): Int = runBlocking {
        val dao = FlashcardDatabase.getDatabase(targetContext).flashcardDao()
        val set = dao.getAllSets().firstOrNull { it.name == TEST_SET_NAME }
            ?: return@runBlocking -1
        dao.getCardsByStatusAndSet(true, set.id).size
    }

    private fun waitForActiveSet(name: String, timeoutMs: Long = 15_000) {
        val setMatcher = allOf(withText(name), isAssignableFrom(Button::class.java))
        waitUntil(timeoutMs, "set '$name' to be active") {
            onView(setMatcher).check(ViewAssertion { view, noViewFoundException ->
                if (noViewFoundException != null) throw noViewFoundException
                val color = (view.background as? ColorDrawable)?.color
                if (color != ACTIVE_SET_COLOR) {
                    throw AssertionError("Set '$name' is not active yet (background=$color)")
                }
            })
            true
        }
    }

    private fun waitForImportResult(timeoutMs: Long) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (isViewDisplayed(withText("Import Complete"))) return
            if (isViewDisplayed(withText("Import Error")) ||
                isViewDisplayed(withText("Import Timeout"))
            ) {
                val details = textOfView(withId(android.R.id.message)) ?: "no details"
                throw AssertionError("Import failed: $details")
            }
            SystemClock.sleep(300)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for import to finish")
    }

    private fun waitForView(matcher: Matcher<View>, timeoutMs: Long = 15_000) {
        waitUntil(timeoutMs, "view $matcher") {
            onView(matcher).check(matches(isDisplayed()))
            true
        }
    }

    private fun waitForCardText(expected: String, timeoutMs: Long = 15_000) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var actual: String? = null
        while (SystemClock.uptimeMillis() < deadline) {
            actual = textOfView(withId(R.id.cardText))
            if (actual == expected) return
            SystemClock.sleep(200)
        }
        throw AssertionError("Timed out waiting for card text '$expected'; actual='$actual'")
    }

    private fun waitUntil(timeoutMs: Long, description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var lastFailure: Throwable? = null
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                if (condition()) return
            } catch (t: Throwable) {
                lastFailure = t
            }
            SystemClock.sleep(200)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for $description", lastFailure)
    }

    private fun isViewDisplayed(matcher: Matcher<View>): Boolean =
        try {
            onView(matcher).check(matches(isDisplayed()))
            true
        } catch (_: Throwable) {
            false
        }

    private fun textOfView(matcher: Matcher<View>): String? {
        var text: String? = null
        try {
            onView(matcher).perform(object : ViewAction {
                override fun getConstraints(): Matcher<View> = isDisplayed()
                override fun getDescription(): String = "read text"
                override fun perform(uiController: UiController, view: View) {
                    text = (view as? TextView)?.text?.toString()
                }
            })
        } catch (_: Throwable) {
            return null
        }
        return text
    }

    private fun clickRightSideOfCard() {
        onView(withId(R.id.cardText)).perform(object : ViewAction {
            override fun getConstraints(): Matcher<View> = isDisplayed()
            override fun getDescription(): String = "click the right side of the card"
            override fun perform(uiController: UiController, view: View) {
                val x = view.width * 0.8f
                val y = view.height / 2f
                val downTime = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
                val up = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, x, y, 0)
                try {
                    view.dispatchTouchEvent(down)
                    view.dispatchTouchEvent(up)
                } finally {
                    down.recycle()
                    up.recycle()
                }
                uiController.loopMainThreadUntilIdle()
            }
        })
    }

    private companion object {
        const val TEST_SET_NAME = "tst"
        const val DRIVE_LINK =
            "https://drive.google.com/file/d/1tt2rJhaFa2rykg4ccQvXhHCpMDFfuFuV/view?usp=drive_link"
        const val ACTIVE_SET_COLOR = 0xFF2196F3.toInt()
        const val IMPORT_TIMEOUT_MS = 120_000L
    }
}
