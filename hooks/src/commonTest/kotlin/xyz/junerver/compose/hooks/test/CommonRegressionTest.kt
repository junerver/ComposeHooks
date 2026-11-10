/*
  Description: Regression tests for time formatting & selection mode fixes
  Author: Junerver
  Date: 2026/11/09
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.hooks.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import xyz.junerver.compose.hooks.SelectionMode
import xyz.junerver.compose.hooks.usedateformat.normalizeDate
import xyz.junerver.compose.hooks.usetimeago.FormatTimeAgoOptions
import xyz.junerver.compose.hooks.usetimeago.formatTimeAgo

class CommonRegressionTest {
    private val now = Instant.fromEpochMilliseconds(1_000_000)

    // region formatTimeAgo rounding

    @Test
    fun time_ago_half_unit_boundary_rounds_up_like_reference_impl() {
        // 恰好 30000ms：minute 单位下 value=0.5，参考实现（JS Math.round）输出 "1 minute ago"；
        // 此前 kotlin.math.round 平局取偶会输出 "0 minutes ago"
        val result = formatTimeAgo(now - 30.seconds, now = now)
        assertEquals("1 minute ago", result)
    }

    @Test
    fun time_ago_two_and_a_half_minutes_rounds_up() {
        val result = formatTimeAgo(now - 150.seconds, now = now)
        assertEquals("3 minutes ago", result)
    }

    @Test
    fun time_ago_ceil_rounding_is_applied() {
        val options = FormatTimeAgoOptions.optionOf { rounding = "ceil" }
        val result = formatTimeAgo(now - 61.seconds, options = options, now = now)
        assertEquals("2 minutes ago", result)
    }

    // endregion

    // region normalizeDate ISO-8601 with offset

    @Test
    fun normalize_date_parses_instant_string_with_z_suffix() {
        val normalized = normalizeDate("2023-12-25T14:30:00Z", TimeZone.UTC)
        assertEquals(LocalDateTime(2023, 12, 25, 14, 30, 0), normalized)
    }

    @Test
    fun normalize_date_parses_instant_string_with_offset() {
        // +08:00 偏移的合法 ISO-8601 串此前会被静默替换为当前时间
        val normalized = normalizeDate("2023-12-25T14:30:00+08:00", TimeZone.UTC)
        assertEquals(LocalDateTime(2023, 12, 25, 6, 30, 0), normalized)
    }

    @Test
    fun normalize_date_still_supports_plain_local_datetime_and_date_only() {
        assertEquals(
            LocalDateTime(2023, 12, 25, 14, 30, 0),
            normalizeDate("2023-12-25T14:30:00", TimeZone.UTC),
        )
        assertEquals(
            LocalDateTime(2023, 12, 25, 0, 0, 0),
            normalizeDate("2023-12-25", TimeZone.UTC),
        )
    }

    // endregion

    // region SelectionMode.SingleSelect null sentinel

    @Test
    fun single_select_default_null_does_not_select_null_key() {
        val mode = SelectionMode.SingleSelect<String?>()
        assertFalse(mode.getInitialSelected(null))

        val modeWithDefault = SelectionMode.SingleSelect<String?>("a")
        assertTrue(modeWithDefault.getInitialSelected("a"))
        assertFalse(modeWithDefault.getInitialSelected(null))
    }

    // endregion
}
