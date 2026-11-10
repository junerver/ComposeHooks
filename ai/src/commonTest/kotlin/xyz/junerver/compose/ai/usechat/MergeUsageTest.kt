/*
  Description: Regression tests for streaming usage merging
  Author: Junerver
  Date: 2026/11/09
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.ai.usechat

import kotlin.test.Test
import kotlin.test.assertEquals

class MergeUsageTest {
    @Test
    fun merges_anthropic_split_usage_across_events() {
        // Anthropic：message_start 只带 input_tokens，message_delta 只带 output_tokens
        val fromMessageStart = ChatUsage(promptTokens = 10, completionTokens = 0, totalTokens = 10)
        val fromMessageDelta = ChatUsage(promptTokens = 0, completionTokens = 25, totalTokens = 25)

        val merged = mergeUsage(fromMessageStart, fromMessageDelta)

        assertEquals(10, merged.promptTokens)
        assertEquals(25, merged.completionTokens)
        assertEquals(35, merged.totalTokens)
    }

    @Test
    fun single_full_usage_event_is_kept_as_is() {
        // OpenAI 兼容接口：最后一个 chunk 一次性下发全量 usage
        val usage = ChatUsage(promptTokens = 3, completionTokens = 4, totalTokens = 7)

        assertEquals(usage, mergeUsage(null, usage))
        assertEquals(usage, mergeUsage(usage, usage))
    }

    @Test
    fun zero_fields_fall_back_to_previous_values() {
        val previous = ChatUsage(promptTokens = 8, completionTokens = 9, totalTokens = 17)
        val next = ChatUsage(promptTokens = 0, completionTokens = 2, totalTokens = 2)

        val merged = mergeUsage(previous, next)

        assertEquals(8, merged.promptTokens)
        assertEquals(2, merged.completionTokens)
        assertEquals(10, merged.totalTokens)
    }
}
