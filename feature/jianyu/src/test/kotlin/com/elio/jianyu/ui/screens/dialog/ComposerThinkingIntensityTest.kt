package com.elio.jianyu.ui.screens.dialog

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.elio.jianyu.ui.screens.dialog.overlays.ComposerFeaturesBottomSheet
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposerThinkingIntensityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun existingEntryCyclesAllLegacyChoicesAndExplainsWhichAnswersUseTheSetting() {
        val selected = mutableStateOf("标准")
        val changes = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                ComposerFeaturesBottomSheet(true, false, selected.value, { event ->
                    if (event is DialogEvent.SelectThinkingIntensity) { selected.value = event.intensity; changes += event.intensity }
                })
            }
        }
        compose.onNodeWithText("思考强度").performClick()
        compose.onNodeWithText("深度").assertIsDisplayed()
        compose.onNodeWithText("思考强度").performClick()
        compose.onNodeWithText("极简").assertIsDisplayed()
        compose.onNodeWithText("思考强度").performClick()
        compose.onNodeWithText("标准").assertIsDisplayed()
        assertEquals(listOf("深度", "极简", "标准"), changes)
        compose.onNodeWithText("用于下一次角色回答和 Life 资料回答", substring = true).assertIsDisplayed()
    }
}
