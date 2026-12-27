package id.ai.aria.conversation

import id.ai.aria.llm.TokenUsage

/**
 * Tokens one round spent, from the usage the provider reported for it. Cached tokens are
 * already part of [TokenUsage.promptTokens] in every wire format, so they are not added again.
 */
fun runSpentTokens(usage: TokenUsage?): Int =
    if (usage == null) 0 else usage.promptTokens + usage.completionTokens

/** Whether a run that has spent [spentTokens] must stop before its next model call. */
fun shouldStopForBudget(spentTokens: Int, budgetTokens: Int?): Boolean =
    budgetTokens != null && spentTokens >= budgetTokens
