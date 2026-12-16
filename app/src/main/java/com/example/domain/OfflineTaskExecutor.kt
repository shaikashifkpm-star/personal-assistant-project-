package com.example.domain

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import com.example.model.ExecutedTaskInfo
import com.example.model.TaskActionType
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.pow
import kotlin.math.sqrt

sealed interface TaskExecutionResult {
    data class Handled(
        val spokenReply: String,
        val taskInfo: ExecutedTaskInfo,
        val newTimerLabel: String? = null,
        val newTimerSeconds: Long? = null,
        val newNoteText: String? = null
    ) : TaskExecutionResult

    data object NotATask : TaskExecutionResult
}

class OfflineTaskExecutor(private val context: Context?) {

    private var torchEnabled = false
    private val decimalFormat = DecimalFormat("#.####")

    fun tryExecute(rawInput: String): TaskExecutionResult {
        val text = rawInput.trim()
        if (text.isBlank()) return TaskExecutionResult.NotATask
        val lower = text.lowercase(Locale.US)

        // 1. Flashlight / Torch
        if (containsAny(lower, "flashlight", "torch", "flash light")) {
            val enable = when {
                containsAny(lower, "off", "disable", "stop", "close") -> false
                containsAny(lower, "on", "enable", "start", "open") -> true
                else -> !torchEnabled
            }
            return toggleFlashlight(enable)
        }

        // 2. Timer
        if (lower.contains("timer") || lower.contains("countdown")) {
            val seconds = parseDurationSeconds(lower)
            if (seconds != null && seconds > 0) {
                val label = extractTimerLabel(text) ?: "Countdown Timer"
                val formatted = formatDurationWords(seconds)
                val systemIntent = if (context != null) {
                    Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, seconds.toInt())
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                } else null
                return TaskExecutionResult.Handled(
                    spokenReply = "Starting a $formatted timer for $label.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.TIMER,
                        title = "Timer Started · $formatted",
                        detail = label,
                        intentToLaunch = systemIntent,
                        intentButtonLabel = "Open in Clock"
                    ),
                    newTimerLabel = label,
                    newTimerSeconds = seconds
                )
            }
        }

        // 3. Alarm
        if (lower.contains("alarm") || lower.startsWith("wake me up")) {
            val parsedTime = parseAlarmTime(lower)
            if (parsedTime != null) {
                val (hour24, minute) = parsedTime
                val displayTime = format12Hour(hour24, minute)
                val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour24)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, "Aura Voice Alarm")
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                return TaskExecutionResult.Handled(
                    spokenReply = "Ready to set an alarm for $displayTime.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.ALARM,
                        title = "Set Alarm · $displayTime",
                        detail = "Tap below to confirm in your Clock app.",
                        intentToLaunch = alarmIntent,
                        intentButtonLabel = "Confirm Alarm"
                    )
                )
            }
        }

        // 4. Volume control
        if (containsAny(lower, "volume", "mute", "unmute")) {
            return handleVolumeCommand(lower)
        }

        // 5. Open apps / device settings
        if (lower.startsWith("open ") || lower.startsWith("launch ")) {
            val target = lower.removePrefix("open ").removePrefix("launch ").trim()
            handleOpenTarget(target)?.let { return it }
        }

        // 6. Call / Dial
        if (lower.startsWith("call ") || lower.startsWith("dial ")) {
            val target = text.substringAfter(" ").trim()
            if (target.isNotBlank()) {
                val digits = target.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
                val uri = if (digits.length >= 3) Uri.parse("tel:$digits") else Uri.parse("tel:")
                val intent = Intent(Intent.ACTION_DIAL, uri)
                return TaskExecutionResult.Handled(
                    spokenReply = "Opening the phone dialer for $target.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.CALL_DIAL,
                        title = "Phone Dialer · $target",
                        detail = if (digits.length >= 3) "Number: $digits" else "Select contact in dialer",
                        intentToLaunch = intent,
                        intentButtonLabel = "Open Dialer"
                    )
                )
            }
        }

        // 7. Send SMS / Text message
        if (lower.startsWith("text ") || lower.startsWith("send message") || lower.startsWith("sms ")) {
            val body = text.substringAfter(" ", "").trim()
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).apply {
                if (body.isNotBlank()) {
                    putExtra("sms_body", body)
                }
            }
            return TaskExecutionResult.Handled(
                spokenReply = "Prepared a text message draft.",
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.SMS_DRAFT,
                    title = "Message Draft",
                    detail = if (body.isNotBlank()) body else "Choose recipient in Messages",
                    intentToLaunch = intent,
                    intentButtonLabel = "Open Messages"
                )
            )
        }

        // 8. Quick Note / Reminder
        if (lower.startsWith("take a note") || lower.startsWith("note that") ||
            lower.startsWith("note:") || lower.startsWith("remember to") ||
            lower.startsWith("remind me to") || lower.startsWith("add reminder")
        ) {
            val noteContent = text
                .replace(Regex("^(take a note:?|note that|note:|remember to|remind me to|add reminder:?)", RegexOption.IGNORE_CASE), "")
                .trim()
            if (noteContent.isNotBlank()) {
                val calIntent = if (context != null) {
                    Intent(Intent.ACTION_INSERT).apply {
                        data = CalendarContract.Events.CONTENT_URI
                        putExtra(CalendarContract.Events.TITLE, noteContent)
                    }
                } else null
                return TaskExecutionResult.Handled(
                    spokenReply = "Saved to your quick notes: $noteContent",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.QUICK_NOTE,
                        title = "Quick Note Saved",
                        detail = noteContent,
                        intentToLaunch = calIntent,
                        intentButtonLabel = "Add to Calendar"
                    ),
                    newNoteText = noteContent
                )
            }
        }

        // 9. Web search
        if (lower.startsWith("search for ") || lower.startsWith("search google for ") ||
            lower.startsWith("search the web for ") || lower.startsWith("google ")
        ) {
            val query = text
                .replace(Regex("^(search the web for|search google for|search for|google)\\s+", RegexOption.IGNORE_CASE), "")
                .trim()
            if (query.isNotBlank()) {
                val url = "https://www.google.com/search?q=${Uri.encode(query)}"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                return TaskExecutionResult.Handled(
                    spokenReply = "Ready to search the web for $query.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.WEB_SEARCH,
                        title = "Web Search · $query",
                        detail = "Tap to view results in browser",
                        intentToLaunch = intent,
                        intentButtonLabel = "Search Browser"
                    )
                )
            }
        }

        // 10. Time / Date / Battery / Connectivity (100% offline status)
        if (containsAny(lower, "what time is it", "current time", "tell me the time", "what's the time")) {
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            return TaskExecutionResult.Handled(
                spokenReply = "It is $timeStr.",
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.DEVICE_STATUS,
                    title = "Current Time · $timeStr",
                    detail = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())
                )
            )
        }

        if (containsAny(lower, "today's date", "what is the date", "what day is it", "what's the date")) {
            val dateStr = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())
            return TaskExecutionResult.Handled(
                spokenReply = "Today is $dateStr.",
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.DEVICE_STATUS,
                    title = "Today's Date",
                    detail = dateStr
                )
            )
        }

        if (containsAny(lower, "battery level", "how much battery", "my battery", "battery percentage")) {
            val bm = context?.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val reply = if (pct in 0..100) "Your battery is at $pct percent." else "Battery level unavailable on this device."
            return TaskExecutionResult.Handled(
                spokenReply = reply,
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.DEVICE_STATUS,
                    title = if (pct in 0..100) "Battery · $pct%" else "Battery Status",
                    detail = reply
                )
            )
        }

        if (containsAny(lower, "am i online", "network status", "internet connection", "wifi status")) {
            val online = checkNetworkOnline()
            val reply = if (online) "You are currently online with active internet." else "You are currently offline. Speech recognition and local tasks remain active."
            return TaskExecutionResult.Handled(
                spokenReply = reply,
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.DEVICE_STATUS,
                    title = if (online) "Status · Online" else "Status · Offline Mode",
                    detail = reply
                )
            )
        }

        // 11. Unit Converter (offline)
        tryConvertUnits(lower)?.let { return it }

        // 12. Calculator / Percentages / Tip (offline)
        tryCalculate(lower)?.let { return it }

        // 13. Help / Capabilities
        if (lower == "help" || lower.contains("what can you do")) {
            val summary = "I can set timers and alarms, toggle your flashlight, adjust volume, open apps, draft texts or calls, save quick notes, calculate math and unit conversions, and answer questions—all starting with offline speech recognition."
            return TaskExecutionResult.Handled(
                spokenReply = summary,
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.DEVICE_STATUS,
                    title = "Aura Voice Capabilities",
                    detail = summary
                )
            )
        }

        return TaskExecutionResult.NotATask
    }

    private fun toggleFlashlight(enable: Boolean): TaskExecutionResult.Handled {
        return try {
            val camManager = context?.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            if (camManager == null) {
                return TaskExecutionResult.Handled(
                    spokenReply = "Camera service is unavailable.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.FLASHLIGHT,
                        title = "Flashlight Unavailable",
                        detail = "Camera service not available."
                    )
                )
            }
            val cameraId = camManager.cameraIdList.firstOrNull { id ->
                camManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (cameraId != null) {
                camManager.setTorchMode(cameraId, enable)
                torchEnabled = enable
                val stateLabel = if (enable) "ON" else "OFF"
                TaskExecutionResult.Handled(
                    spokenReply = "Flashlight turned $stateLabel.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.FLASHLIGHT,
                        title = "Flashlight · $stateLabel",
                        detail = "Device camera torch toggled offline.",
                        isToggleOn = enable
                    )
                )
            } else {
                TaskExecutionResult.Handled(
                    spokenReply = "This device doesn't report a camera flashlight.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.FLASHLIGHT,
                        title = "Flashlight Unavailable",
                        detail = "No hardware torch found on this device."
                    )
                )
            }
        } catch (e: Exception) {
            TaskExecutionResult.Handled(
                spokenReply = "Couldn't toggle flashlight on this device.",
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.FLASHLIGHT,
                    title = "Flashlight Error",
                    detail = e.localizedMessage ?: "Torch control unavailable"
                )
            )
        }
    }

    private fun handleVolumeCommand(lower: String): TaskExecutionResult.Handled {
        val audioManager = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return TaskExecutionResult.Handled(
                spokenReply = "Audio service is unavailable.",
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.VOLUME,
                    title = "Volume Unavailable",
                    detail = "AudioManager not available."
                )
            )
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        val percentMatch = Regex("(\\d{1,3})\\s*(%|percent)").find(lower)
        val targetVol = when {
            percentMatch != null -> {
                val pct = percentMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 50
                (maxVol * pct / 100f).toInt().coerceIn(0, maxVol)
            }
            containsAny(lower, "unmute") -> (maxVol * 0.5f).toInt().coerceAtLeast(1)
            containsAny(lower, "mute", "silent", "zero") -> 0
            containsAny(lower, "up", "louder", "increase", "raise") ->
                (currentVol + (maxVol / 5).coerceAtLeast(1)).coerceAtMost(maxVol)
            containsAny(lower, "down", "quieter", "lower", "decrease") ->
                (currentVol - (maxVol / 5).coerceAtLeast(1)).coerceAtLeast(0)
            else -> currentVol
        }

        audioManager.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            targetVol,
            AudioManager.FLAG_SHOW_UI
        )
        val pctDisplay = if (maxVol > 0) (targetVol * 100 / maxVol) else 0
        return TaskExecutionResult.Handled(
            spokenReply = "Media volume set to $pctDisplay percent.",
            taskInfo = ExecutedTaskInfo(
                actionType = TaskActionType.VOLUME,
                title = "Media Volume · $pctDisplay%",
                detail = "Adjusted offline via AudioManager"
            )
        )
    }

    private fun handleOpenTarget(target: String): TaskExecutionResult.Handled? {
        val (label, intent) = when {
            target.contains("camera") -> "Camera" to Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            target.contains("wifi") || target.contains("wi-fi") ->
                "Wi-Fi Settings" to Intent(Settings.ACTION_WIFI_SETTINGS)
            target.contains("bluetooth") ->
                "Bluetooth Settings" to Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            target.contains("setting") ->
                "Settings" to Intent(Settings.ACTION_SETTINGS)
            target.contains("clock") || target.contains("alarm") ->
                "Clock & Alarms" to Intent(AlarmClock.ACTION_SHOW_ALARMS)
            target.contains("calendar") -> {
                val calIntent = Intent(Intent.ACTION_VIEW).apply {
                    data = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
                }
                "Calendar" to calIntent
            }
            target.contains("calculator") -> {
                val calcIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_APP_CALCULATOR)
                }
                "Calculator" to calcIntent
            }
            target.contains("browser") || target.contains("chrome") ->
                "Web Browser" to Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
            else -> return null
        }

        return TaskExecutionResult.Handled(
            spokenReply = "Opening $label.",
            taskInfo = ExecutedTaskInfo(
                actionType = TaskActionType.OPEN_APP,
                title = "Launch · $label",
                detail = "Tap to open $label",
                intentToLaunch = intent,
                intentButtonLabel = "Open $label"
            )
        )
    }

    private fun parseDurationSeconds(lower: String): Long? {
        var total = 0L
        val pattern = Regex("(\\d+)\\s*(hours?|hrs?|hr|h|minutes?|mins?|min|m|seconds?|secs?|sec|s)\\b")
        val matches = pattern.findAll(lower).toList()
        if (matches.isEmpty()) return null
        for (match in matches) {
            val value = match.groupValues[1].toLongOrNull() ?: continue
            val unit = match.groupValues[2]
            total += when {
                unit.startsWith("h") -> value * 3600L
                unit.startsWith("m") -> value * 60L
                else -> value
            }
        }
        return total.takeIf { it > 0 }
    }

    private fun extractTimerLabel(original: String): String? {
        val forMatch = Regex("\\bfor\\s+([a-zA-Z][a-zA-Z0-9\\s]{1,24})$", RegexOption.IGNORE_CASE)
            .find(original.trim())
        val candidate = forMatch?.groupValues?.get(1)?.trim() ?: return null
        if (Regex("^\\d+\\s*(sec|min|hour|hr|s|m|h)", RegexOption.IGNORE_CASE).containsMatchIn(candidate)) {
            return null
        }
        return candidate.replaceFirstChar { it.uppercase() }
    }

    private fun parseAlarmTime(lower: String): Pair<Int, Int>? {
        val match = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?").find(lower)
            ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val amPm = match.groupValues[3].replace(".", "")

        if (minute !in 0..59) return null
        if (amPm == "pm" && hour in 1..11) hour += 12
        else if (amPm == "am" && hour == 12) hour = 0
        else if (amPm.isEmpty() && hour in 1..6) {
            val nowHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (nowHour >= 12) hour += 12
        }
        if (hour !in 0..23) return null
        return hour to minute
    }

    private fun format12Hour(hour24: Int, minute: Int): String {
        val amPm = if (hour24 >= 12) "PM" else "AM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return String.format(Locale.US, "%d:%02d %s", hour12, minute, amPm)
    }

    private fun formatDurationWords(totalSeconds: Long): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return buildList {
            if (h > 0) add("$h ${if (h == 1L) "hour" else "hours"}")
            if (m > 0) add("$m ${if (m == 1L) "minute" else "minutes"}")
            if (s > 0) add("$s ${if (s == 1L) "second" else "seconds"}")
        }.joinToString(" ")
    }

    private fun tryConvertUnits(lower: String): TaskExecutionResult.Handled? {
        val match = Regex(
            "(-?\\d+(?:\\.\\d+)?)\\s*(miles?|mi|kilometers?|km|meters?|m|feet|foot|ft|inches?|in|pounds?|lbs?|lb|kilograms?|kg|ounces?|oz|grams?|g|liters?|l|gallons?|gal|fahrenheit|f|celsius|c)\\s+(?:to|in|into)\\s+(miles?|mi|kilometers?|km|meters?|m|feet|foot|ft|inches?|in|pounds?|lbs?|lb|kilograms?|kg|ounces?|oz|grams?|g|liters?|l|gallons?|gal|fahrenheit|f|celsius|c)\\b"
        ).find(lower) ?: return null

        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val from = normalizeUnit(match.groupValues[2])
        val to = normalizeUnit(match.groupValues[3])

        val result: Double? = when {
            from == "f" && to == "c" -> (value - 32.0) * 5.0 / 9.0
            from == "c" && to == "f" -> value * 9.0 / 5.0 + 32.0
            from in listOf("mi", "km", "m", "ft", "in") && to in listOf("mi", "km", "m", "ft", "in") -> {
                val meters = when (from) {
                    "mi" -> value * 1609.344
                    "km" -> value * 1000.0
                    "m" -> value
                    "ft" -> value * 0.3048
                    "in" -> value * 0.0254
                    else -> value
                }
                when (to) {
                    "mi" -> meters / 1609.344
                    "km" -> meters / 1000.0
                    "m" -> meters
                    "ft" -> meters / 0.3048
                    "in" -> meters / 0.0254
                    else -> meters
                }
            }
            from in listOf("lb", "kg", "oz", "g") && to in listOf("lb", "kg", "oz", "g") -> {
                val grams = when (from) {
                    "lb" -> value * 453.59237
                    "kg" -> value * 1000.0
                    "oz" -> value * 28.349523
                    "g" -> value
                    else -> value
                }
                when (to) {
                    "lb" -> grams / 453.59237
                    "kg" -> grams / 1000.0
                    "oz" -> grams / 28.349523
                    "g" -> grams
                    else -> grams
                }
            }
            from in listOf("l", "gal") && to in listOf("l", "gal") -> {
                val liters = if (from == "gal") value * 3.78541 else value
                if (to == "gal") liters / 3.78541 else liters
            }
            else -> null
        }

        if (result == null) return null
        val formattedResult = decimalFormat.format(result)
        val formattedInput = decimalFormat.format(value)
        val reply = "$formattedInput $from equals $formattedResult $to."
        return TaskExecutionResult.Handled(
            spokenReply = reply,
            taskInfo = ExecutedTaskInfo(
                actionType = TaskActionType.CONVERSION,
                title = "$formattedInput $from = $formattedResult $to",
                detail = "Computed 100% offline"
            )
        )
    }

    private fun normalizeUnit(raw: String): String = when {
        raw.startsWith("mi") -> "mi"
        raw.startsWith("km") || raw.startsWith("kilo") && raw.contains("m") -> "km"
        raw == "m" || raw.startsWith("meter") -> "m"
        raw.startsWith("f") && raw.length > 1 && !raw.startsWith("ft") && !raw.startsWith("fo") && !raw.startsWith("fe") -> "f"
        raw == "f" -> "f"
        raw.startsWith("c") -> "c"
        raw == "ft" || raw.startsWith("foot") || raw.startsWith("feet") -> "ft"
        raw == "in" || raw.startsWith("inch") -> "in"
        raw.startsWith("lb") || raw.startsWith("pound") -> "lb"
        raw.startsWith("kg") || raw.startsWith("kilogram") -> "kg"
        raw.startsWith("oz") || raw.startsWith("ounce") -> "oz"
        raw == "g" || raw.startsWith("gram") -> "g"
        raw == "l" || raw.startsWith("liter") -> "l"
        raw.startsWith("gal") -> "gal"
        else -> raw
    }

    private fun tryCalculate(lower: String): TaskExecutionResult.Handled? {
        // Tip / Percentage shortcut
        val pctMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:%|percent)\\s*(?:tip\\s+on|of)\\s*\\$?(\\d+(?:\\.\\d+)?)").find(lower)
        if (pctMatch != null) {
            val pct = pctMatch.groupValues[1].toDoubleOrNull() ?: return null
            val base = pctMatch.groupValues[2].toDoubleOrNull() ?: return null
            val amount = base * pct / 100.0
            val formatted = decimalFormat.format(amount)
            val totalFormatted = decimalFormat.format(base + amount)
            val isTip = lower.contains("tip")
            val reply = if (isTip) {
                "A ${decimalFormat.format(pct)}% tip on $base is $formatted, making the total $totalFormatted."
            } else {
                "${decimalFormat.format(pct)}% of $base is $formatted."
            }
            return TaskExecutionResult.Handled(
                spokenReply = reply,
                taskInfo = ExecutedTaskInfo(
                    actionType = TaskActionType.CALCULATOR,
                    title = if (isTip) "Tip: $formatted · Total: $totalFormatted" else "Result: $formatted",
                    detail = reply
                )
            )
        }

        // Square root shortcut
        val sqrtMatch = Regex("square root of\\s+(\\d+(?:\\.\\d+)?)").find(lower)
        if (sqrtMatch != null) {
            val v = sqrtMatch.groupValues[1].toDoubleOrNull() ?: return null
            if (v >= 0) {
                val res = decimalFormat.format(sqrt(v))
                return TaskExecutionResult.Handled(
                    spokenReply = "The square root of ${decimalFormat.format(v)} is $res.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.CALCULATOR,
                        title = "√${decimalFormat.format(v)} = $res",
                        detail = "Computed offline"
                    )
                )
            }
        }

        // Normalized arithmetic expression
        val cleaned = lower
            .replace(Regex("^(what is|what's|calculate|compute|solve)\\s+"), "")
            .replace("times", "*")
            .replace("multiplied by", "*")
            .replace(" x ", " * ")
            .replace("divided by", "/")
            .replace("over", "/")
            .replace("plus", "+")
            .replace("minus", "-")
            .replace("to the power of", "^")
            .replace("?", "")
            .trim()

        if (cleaned.any { it in listOf('+', '-', '*', '/', '^') } &&
            cleaned.all { it.isDigit() || it in "+-*/^(). " }
        ) {
            val evaluated = evaluateExpression(cleaned)
            if (evaluated != null && !evaluated.isNaN() && !evaluated.isInfinite()) {
                val formatted = decimalFormat.format(evaluated)
                return TaskExecutionResult.Handled(
                    spokenReply = "$cleaned equals $formatted.",
                    taskInfo = ExecutedTaskInfo(
                        actionType = TaskActionType.CALCULATOR,
                        title = "$cleaned = $formatted",
                        detail = "Computed 100% offline"
                    )
                )
            }
        }
        return null
    }

    private fun evaluateExpression(expr: String): Double? {
        return runCatching {
            object {
                var pos = -1
                var ch = 0

                fun nextChar() {
                    ch = if (++pos < expr.length) expr[pos].code else -1
                }

                fun eat(charToEat: Int): Boolean {
                    while (ch == ' '.code) nextChar()
                    if (ch == charToEat) {
                        nextChar()
                        return true
                    }
                    return false
                }

                fun parse(): Double {
                    nextChar()
                    val x = parseExpression()
                    if (pos < expr.length) throw IllegalArgumentException("Unexpected char")
                    return x
                }

                fun parseExpression(): Double {
                    var x = parseTerm()
                    while (true) {
                        when {
                            eat('+'.code) -> x += parseTerm()
                            eat('-'.code) -> x -= parseTerm()
                            else -> return x
                        }
                    }
                }

                fun parseTerm(): Double {
                    var x = parseFactor()
                    while (true) {
                        when {
                            eat('*'.code) -> x *= parseFactor()
                            eat('/'.code) -> x /= parseFactor()
                            else -> return x
                        }
                    }
                }

                fun parseFactor(): Double {
                    if (eat('+'.code)) return parseFactor()
                    if (eat('-'.code)) return -parseFactor()
                    var x: Double
                    val startPos = pos
                    if (eat('('.code)) {
                        x = parseExpression()
                        if (!eat(')'.code)) throw IllegalArgumentException("Missing ')'")
                    } else if (ch in '0'.code..'9'.code || ch == '.'.code) {
                        while (ch in '0'.code..'9'.code || ch == '.'.code) nextChar()
                        x = expr.substring(startPos, pos).toDouble()
                    } else {
                        throw IllegalArgumentException("Unexpected char")
                    }
                    if (eat('^'.code)) x = x.pow(parseFactor())
                    return x
                }
            }.parse()
        }.getOrNull()
    }

    private fun checkNetworkOnline(): Boolean {
        val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean {
        return keywords.any { text.contains(it) }
    }
}
