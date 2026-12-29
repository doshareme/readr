package labs.dx.readr

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class HomeScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeScreen_showsAddDocumentInLibrary() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Add document").fetchSemanticsNodes().isNotEmpty()
        }
        if (composeRule.onAllNodesWithText("Go to library").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithText("Go to library").performClick()
        }
        composeRule.onNodeWithText("Library").assertIsDisplayed()
        composeRule.onNodeWithText("Add document").assertIsDisplayed()
    }
}
