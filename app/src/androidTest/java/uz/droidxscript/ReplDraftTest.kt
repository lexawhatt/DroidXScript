package uz.droidxscript

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.ui.MainViewModel

class ReplDraftTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun browsingHistoryRestoresTheUnsubmittedDraft() {
        rule.runOnIdle {
            val model = ViewModelProvider(rule.activity)[MainViewModel::class.java]
            model.onReplInputChanged("1 + 2")
            model.evalRepl()
            val draft = "const item = {\n  name: '🚀'"
            model.onReplInputChanged(draft)
            repeat(2) { model.replHistoryPrevious() }
            assertEquals("1 + 2", model.replInput.value)
            model.replHistoryNext()
            assertEquals(draft, model.replInput.value)
            model.replHistoryPrevious()
            model.onReplInputChanged("edited recall")
            model.replHistoryNext()
            assertEquals("edited recall", model.replInput.value)
            model.replHistoryPrevious()
            model.replHistoryNext()
            assertEquals("edited recall", model.replInput.value)
        }
    }
}
