package io.valroot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.onboarding.OnboardingGoal
import io.valroot.core.onboarding.OnboardingPresentation
import io.valroot.core.onboarding.OnboardingReducer
import io.valroot.core.onboarding.OnboardingState
import io.valroot.core.onboarding.OnboardingStep
import io.valroot.core.sources.SourceWorkflow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class OnboardingScreenTest {
    @Test
    fun formAndConversationShareAnswersBackAndOptionalCompletion() {
        var state by mutableStateOf(OnboardingState(step = OnboardingStep.GOALS, goals = setOf(OnboardingGoal.BALANCES)))
        var finished = false
        runDesktopComposeUiTest(width = 420, height = 900) {
            setContent {
                ValrootTheme(AppearanceTheme.LIGHT) {
                    OnboardingScreen(state, false, null, { state = OnboardingReducer.reduce(state, it) }) { finished = true }
                }
            }
            onNodeWithTag("onboarding-goal-BALANCES").performScrollTo().assertIsSelected()
            onNodeWithTag("onboarding").performScrollToNode(hasText("Guided conversation"))
            onNodeWithText("Guided conversation").performClick()
            assertEquals(OnboardingPresentation.ASSISTED, state.presentation)
            onNodeWithTag("onboarding").performScrollToNode(hasText("Continue"))
            onNodeWithText("Continue").performClick()
            assertEquals(OnboardingStep.SOURCES, state.step)
            onNodeWithTag("onboarding").performScrollToNode(hasText("Back"))
            onNodeWithText("Back").performClick()
            assertEquals(OnboardingStep.WELCOME, state.step)
            assertEquals(setOf(OnboardingGoal.BALANCES), state.goals)
            repeat(2) {
                onNodeWithTag("onboarding").performScrollToNode(hasText("Continue"))
                onNodeWithText("Continue").performClick()
            }
            onNodeWithTag("onboarding").performScrollToNode(hasTestTag("onboarding-finish"))
            onNodeWithTag("onboarding-finish").performClick()
            assertTrue(finished)
        }
    }

    @Test
    fun readyOffersFullAddWorkflowAndOfflinePortfolio() {
        var add = false
        var portfolio = false
        runDesktopComposeUiTest(width = 420, height = 900) {
            setContent {
                ValrootTheme(AppearanceTheme.LIGHT) {
                    OnboardingScreen(
                        OnboardingState(step = OnboardingStep.READY),
                        false,
                        null,
                        {},
                        onAdd = { add = true },
                        onFinish = { portfolio = true },
                    )
                }
            }
            onNodeWithTag("onboarding").performScrollToNode(hasTestTag("onboarding-add"))
            onNodeWithTag("onboarding-add").performClick()
            assertTrue(add)
            onNodeWithTag("onboarding").performScrollToNode(hasTestTag("onboarding-finish"))
            onNodeWithTag("onboarding-finish").performClick()
            assertTrue(portfolio)
        }
    }

    @Test
    fun selectedSourceOffersOnlyItsImplementedWorkflowAfterReview() {
        val actions = mutableListOf<OnboardingAction>()
        var workflow: SourceWorkflow? = null
        runDesktopComposeUiTest(width = 1000, height = 800) {
            setContent {
                ValrootTheme(AppearanceTheme.LIGHT) {
                    OnboardingScreen(
                        OnboardingState(step = OnboardingStep.READY, sourceIds = setOf("bitcoin-public-wallet")),
                        false,
                        null,
                        { actions.add(it) },
                    ) { workflow = it }
                }
            }
            onNodeWithTag("onboarding").performScrollToNode(hasText("Continue with Bitcoin public wallet"))
            onNodeWithText("Continue with Bitcoin public wallet").performScrollTo().performClick()
            assertEquals(SourceWorkflow.BITCOIN_PUBLIC_WALLET, workflow)
            // The last step finishes with its own buttons: no skip or start-over beside them.
            assertTrue(onAllNodesWithText("Skip setup for now").fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithText("Start over").fetchSemanticsNodes().isEmpty())
            onNodeWithTag("onboarding").performScrollToNode(hasText("Back"))
            onNodeWithText("Back").performScrollTo().performClick()
            assertEquals(listOf<OnboardingAction>(OnboardingAction.Back), actions)
        }
    }

    @Test
    fun saveFailureRetainsStepAndRetryActionsInCompactLandscape() {
        runDesktopComposeUiTest(width = 640, height = 360) {
            setContent {
                ValrootTheme(AppearanceTheme.LIGHT) {
                    OnboardingScreen(OnboardingState(step = OnboardingStep.GOALS), false, "Could not save setup", {}, onFinish = {})
                }
            }
            onNodeWithTag("onboarding").performScrollToNode(hasText("Could not save setup"))
            onNodeWithText("Could not save setup").performScrollTo().assertIsDisplayed()
            onNodeWithTag("onboarding").performScrollToNode(hasText("Continue"))
            onNodeWithText("Continue").performScrollTo().assertIsDisplayed()
            onNodeWithTag("onboarding").performScrollToNode(hasText("Back"))
            onNodeWithText("Back").performScrollTo().assertIsDisplayed()
        }
    }
}
