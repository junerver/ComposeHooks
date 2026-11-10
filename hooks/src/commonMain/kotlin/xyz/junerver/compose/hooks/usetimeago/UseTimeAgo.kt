package xyz.junerver.compose.hooks.usetimeago

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import xyz.junerver.compose.hooks.utils.currentInstant
import xyz.junerver.compose.hooks.utils.toLocalDateTime
import xyz.junerver.compose.hooks.Options
import xyz.junerver.compose.hooks.useeffect.useEffectImpl
import xyz.junerver.compose.hooks.usetimestamp.useTimestampImpl
import xyz.junerver.compose.hooks.uselatest.useLatestStateImpl
import xyz.junerver.compose.hooks.useDynamicOptions
import xyz.junerver.compose.hooks.usestate.useStateImpl

/*
  Description: Reactive time ago. Automatically update the time ago string when the time changes.
  Author: Junerver
  Date: 2025/6/24-16:22
  Email: junerver@gmail.com
  Version: v1.0
*/

/**
 * Default time unit names
 */
enum class TimeAgoUnitNames {
    SECOND,
    MINUTE,
    HOUR,
    DAY,
    WEEK,
    MONTH,
    YEAR,
}

/**
 * Time formatters for customizing time difference display format
 */
typealias TimeUnitMessageFormatter = (n: Int) -> String
typealias TimeAgoMessageFormatter = (unit: String) -> String

/**
 * Built-in time difference messages
 */
interface TimeAgoMessagesBuiltIn {
    val justNow: String
    val past: TimeAgoMessageFormatter
    val future: TimeAgoMessageFormatter
    val invalid: String
}

/**
 * Time difference message configuration
 */
interface TimeAgoMessages : TimeAgoMessagesBuiltIn {
    val second: TimeUnitMessageFormatter
    val minute: TimeUnitMessageFormatter
    val hour: TimeUnitMessageFormatter
    val day: TimeUnitMessageFormatter
    val week: TimeUnitMessageFormatter
    val month: TimeUnitMessageFormatter
    val year: TimeUnitMessageFormatter
}

/**
 * Default Chinese time difference messages
 */
object DefaultChineseTimeAgoMessages : TimeAgoMessages {
    override val justNow: String = "刚刚"
    override val past: TimeAgoMessageFormatter = { unit -> "${unit}前" }
    override val future: TimeAgoMessageFormatter = { unit -> "${unit}后" }
    override val invalid: String = "无效日期"
    override val second: TimeUnitMessageFormatter = { n -> "${n}秒" }
    override val minute: TimeUnitMessageFormatter = { n -> "${n}分钟" }
    override val hour: TimeUnitMessageFormatter = { n -> "${n}小时" }
    override val day: TimeUnitMessageFormatter = { n -> "${n}天" }
    override val week: TimeUnitMessageFormatter = { n -> "${n}周" }
    override val month: TimeUnitMessageFormatter = { n -> "${n}个月" }
    override val year: TimeUnitMessageFormatter = { n -> "${n}年" }
}

/**
 * Default English time difference messages
 */
object DefaultEnglishTimeAgoMessages : TimeAgoMessages {
    override val justNow: String = "just now"
    override val past: TimeAgoMessageFormatter = { unit -> "$unit ago" }
    override val future: TimeAgoMessageFormatter = { unit -> "in $unit" }
    override val invalid: String = "invalid date"
    override val second: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "second" else "seconds"}" }
    override val minute: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "minute" else "minutes"}" }
    override val hour: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "hour" else "hours"}" }
    override val day: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "day" else "days"}" }
    override val week: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "week" else "weeks"}" }
    override val month: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "month" else "months"}" }
    override val year: TimeUnitMessageFormatter = { n -> "$n ${if (n == 1) "year" else "years"}" }
}

/**
 * Time unit definition
 */
data class TimeAgoUnit(
    val max: Long,
    val value: Long,
    val name: TimeAgoUnitNames,
)

/**
 * Format time difference options
 */
@Stable
open class FormatTimeAgoOptions internal constructor(
    /**
     * Maximum unit (millisecond difference), exceeding this value will display full date instead of relative time
     */
    var max: Long? = null,
    /**
     * Full date formatter
     */
    var fullDateFormatter: ((Instant) -> String)? = null,
    /**
     * Time difference message configuration
     */
    var messages: TimeAgoMessages = DefaultEnglishTimeAgoMessages,
    /**
     * Whether to show second-level units (default minimum is minute)
     */
    var showSecond: Boolean = false,
    /**
     * Rounding method
     */
    var rounding: String = "round",
    /**
     * Custom units
     */
    var units: List<TimeAgoUnit>? = null,
) {
    companion object : Options<FormatTimeAgoOptions>(::FormatTimeAgoOptions)
}

/**
 * Use time difference options
 */
@Stable
data class UseTimeAgoOptions internal constructor(
    /**
     * Update interval, set to 0 to disable automatic updates
     */
    var updateInterval: Duration = 30.seconds,
) : FormatTimeAgoOptions() {
    companion object : Options<UseTimeAgoOptions>(::UseTimeAgoOptions)
}

/**
 * Default time unit list
 */
private val DEFAULT_UNITS = listOf(
    TimeAgoUnit(60000, 1000, TimeAgoUnitNames.SECOND),
    TimeAgoUnit(2760000, 60000, TimeAgoUnitNames.MINUTE),
    TimeAgoUnit(72000000, 3600000, TimeAgoUnitNames.HOUR),
    TimeAgoUnit(518400000, 86400000, TimeAgoUnitNames.DAY),
    TimeAgoUnit(2419200000, 604800000, TimeAgoUnitNames.WEEK),
    TimeAgoUnit(28512000000, 2592000000, TimeAgoUnitNames.MONTH),
    TimeAgoUnit(Long.MAX_VALUE, 31536000000, TimeAgoUnitNames.YEAR),
)

/**
 * Format time difference
 *
 * @param from Start time
 * @param options Formatting options
 * @param now Current time (defaults to system current time)
 * @return Formatted time difference string
 */
fun formatTimeAgo(from: Instant, options: FormatTimeAgoOptions = FormatTimeAgoOptions(), now: Instant = currentInstant): String {
    require(options.max == null || options.max!! >= 0) { "formatTimeAgo max must not be negative" }
    val difference = now - from
    val absDiff = if (difference < Duration.ZERO) (-difference).inWholeMilliseconds else difference.inWholeMilliseconds
    val isPast = difference > Duration.ZERO

    // Check if exceeds maximum unit
    if (options.max != null && absDiff > options.max!!) {
        return options.fullDateFormatter?.invoke(from) ?: from.toLocalDateTime().toString()
    }

    // If time difference is very small, show "just now"
    if (absDiff == 0L || (absDiff < 30000 && !options.showSecond)) {
        return options.messages.justNow
    }

    // Use custom units or default units
    val units = options.units ?: DEFAULT_UNITS
    require(units.isNotEmpty()) { "formatTimeAgo units must not be empty" }
    require(units.all { it.max > 0 && it.value > 0 }) { "formatTimeAgo unit max and value must be positive" }
    val filteredUnits = if (options.showSecond) units else units.filter { it.name != TimeAgoUnitNames.SECOND }
    require(filteredUnits.isNotEmpty()) { "formatTimeAgo units must contain a non-second unit when showSecond is false" }

    // Find suitable time unit
    val unit = filteredUnits.find { absDiff < it.max } ?: filteredUnits.last()
    val value = absDiff.toDouble() / unit.value

    // Process value according to rounding method
    // 注意：kotlin.math.round 是"平局取偶"（rint 语义），与参考实现（JS Math.round，平局远离零/向上）不一致，
    // 恰好 0.5 个单位时会输出 "0 minutes ago"，这里改用 roundToLong（平局向正无穷）。
    val roundedValue = when (options.rounding) {
        "floor" -> floor(value).toLong()
        "ceil" -> ceil(value).toLong()
        else -> value.roundToLong()
    }

    // Get unit string
    val messageValue = roundedValue.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val unitStr = when (unit.name) {
        TimeAgoUnitNames.SECOND -> options.messages.second(messageValue)
        TimeAgoUnitNames.MINUTE -> options.messages.minute(messageValue)
        TimeAgoUnitNames.HOUR -> options.messages.hour(messageValue)
        TimeAgoUnitNames.DAY -> options.messages.day(messageValue)
        TimeAgoUnitNames.WEEK -> options.messages.week(messageValue)
        TimeAgoUnitNames.MONTH -> options.messages.month(messageValue)
        TimeAgoUnitNames.YEAR -> options.messages.year(messageValue)
    }

    // Format final string based on past/future
    return if (isPast) {
        options.messages.past(unitStr)
    } else {
        options.messages.future(unitStr)
    }
}

/**
 * Time difference hook
 *
 * This hook provides a way to display reactive time differences, automatically updating the time difference string based on the configured interval.
 *
 * @param time The time point to calculate the time difference from
 * @param optionsOf Lambda to configure time difference options
 * @return State containing the formatted time difference string
 *
 * @example
 * ```kotlin
 * // Basic usage
 * val timeAgo = useTimeAgo(Clock.System.now() - 5.minutes) {
 *     updateInterval = 1.seconds
 * }
 * Text(text = timeAgo.value) // Displays "5 minutes ago"
 *
 * // Custom format
 * val customTimeAgo = useTimeAgo(Clock.System.now() - 1.days) {
 *     messages = DefaultEnglishTimeAgoMessages
 *     showSecond = true
 * }
 * Text(text = customTimeAgo.value) // Displays "1 day ago"
 * ```
 */
@Composable
fun useTimeAgoImpl(time: Instant, optionsOf: UseTimeAgoOptions.() -> Unit = {}): State<String> = useTimeAgo(time, useDynamicOptions(optionsOf))

/**
 * Internal implementation of the time difference hook
 *
 * @param time The time point to calculate the time difference from
 * @param options Time difference options
 * @return State containing the formatted time difference string
 */
@Composable
private fun useTimeAgo(time: Instant, options: UseTimeAgoOptions): State<String> {
    val updateInterval = options.updateInterval
    require(updateInterval >= Duration.ZERO) { "useTimeAgo updateInterval must not be negative" }
    val effectiveInterval = if (updateInterval > Duration.ZERO) updateInterval else 1.seconds
    val timestampHolder = useTimestampImpl(
        optionsOf = { interval = effectiveInterval },
        autoResume = false,
    )
    useEffectImpl(updateInterval) {
        if (updateInterval > Duration.ZERO) {
            timestampHolder.resume()
        } else {
            timestampHolder.pause()
        }
    }
    val timeState = useLatestStateImpl(time)
    val maxState = useLatestStateImpl(options.max)
    val fullDateFormatterState = useLatestStateImpl(options.fullDateFormatter)
    val messagesState = useLatestStateImpl(options.messages)
    val showSecondState = useLatestStateImpl(options.showSecond)
    val roundingState = useLatestStateImpl(options.rounding)
    val unitsState = useLatestStateImpl(options.units)
    return useStateImpl {
        val currentOptions = FormatTimeAgoOptions.optionOf {
            max = maxState.value
            fullDateFormatter = fullDateFormatterState.value
            messages = messagesState.value
            showSecond = showSecondState.value
            rounding = roundingState.value
            units = unitsState.value
        }
        formatTimeAgo(
            from = timeState.value,
            options = currentOptions,
            now = Instant.fromEpochMilliseconds(timestampHolder.state.value),
        )
    }
}
