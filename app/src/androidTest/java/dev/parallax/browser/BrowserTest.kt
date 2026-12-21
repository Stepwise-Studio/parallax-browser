package dev.parallax.browser

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*

class BrowserTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun roomRoundTrip() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(ctx, LibraryDb::class.java).build()
        try {
            val dao = db.dao()
            val tabs = listOf(Tab(url="https://example.org",active=true),Tab(position=1))
            dao.replace(tabs)
            Assert.assertEquals(tabs,dao.tabs())
            val mark = Link("Bookmarks",tabs.first().url,"Test")
            dao.save(mark)
            dao.save(mark.copy(kind="History"))
            dao.clear("History")
            Assert.assertEquals(listOf(mark),dao.links().first())
            dao.remove(mark)
            Assert.assertTrue(dao.links().first().isEmpty())
        } finally { db.close() }
    }
    @Test fun libraryControls() {
        ui.waitUntil(10000) { ui.onAllNodesWithContentDescription("Page actions").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Page actions").performClick()
        ui.onNodeWithText("Settings").performScrollTo().performClick()
        ui.onNodeWithText("Engine").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("DuckDuckGo").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Engine").performClick()
        ui.onNodeWithText("Engine").performClick()
    }
}
