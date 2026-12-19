package com.stepinjector.app

import android.app.DatePickerDialog
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.lifecycleScope
import com.stepinjector.app.databinding.ActivityMainBinding
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var healthConnectClient: HealthConnectClient

    private var selectedDate: LocalDate = LocalDate.now()

    /** Health Connect enforces a hard cap of 1,000,000 steps per single record. */
    private val maxStepsPerRecord = 1_000_000L

    private val permissions = setOf(
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
    )

    private val requestPermissionsLauncher =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            if (granted.containsAll(permissions)) {
                binding.statusText.text = "Health Connect permissions granted."
                refreshTodayTotal()
            } else {
                binding.statusText.text = "Health Connect permissions were not granted."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        updateDateButtonLabel()

        when (HealthConnectClient.getSdkStatus(this)) {
            HealthConnectClient.SDK_UNAVAILABLE -> {
                binding.statusText.text = "Health Connect is not available on this device."
                binding.permissionButton.isEnabled = false
                binding.addStepsButton.isEnabled = false
                return
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                binding.statusText.text = "Please update the Health Connect app from the Play Store, then reopen this app."
                binding.permissionButton.isEnabled = false
                binding.addStepsButton.isEnabled = false
                return
            }
        }

        healthConnectClient = HealthConnectClient.getOrCreate(this)

        binding.permissionButton.setOnClickListener {
            lifecycleScope.launch {
                val granted = healthConnectClient.permissionController.getGrantedPermissions()
                if (granted.containsAll(permissions)) {
                    binding.statusText.text = "Health Connect permissions already granted."
                    refreshTodayTotal()
                } else {
                    requestPermissionsLauncher.launch(permissions)
                }
            }
        }

        binding.dateButton.setOnClickListener { showDatePicker() }

        binding.addStepsButton.setOnClickListener { onAddStepsClicked() }

        lifecycleScope.launch {
            val granted = healthConnectClient.permissionController.getGrantedPermissions()
            if (granted.containsAll(permissions)) {
                binding.statusText.text = "Health Connect permissions already granted."
                refreshTodayTotal()
            } else {
                binding.statusText.text = "Health Connect permissions are required before adding steps."
            }
        }
    }

    private fun showDatePicker() {
        val picker = DatePickerDialog(
            this,
            { _, year, month, dayOfMonth ->
                selectedDate = LocalDate.of(year, month + 1, dayOfMonth)
                updateDateButtonLabel()
            },
            selectedDate.year,
            selectedDate.monthValue - 1,
            selectedDate.dayOfMonth,
        )
        // Health Connect also rejects records dated in the future.
        picker.datePicker.maxDate = System.currentTimeMillis()
        picker.show()
    }

    private fun updateDateButtonLabel() {
        val label = if (selectedDate == LocalDate.now()) {
            "Today (${selectedDate.format(DateTimeFormatter.ISO_LOCAL_DATE)})"
        } else {
            selectedDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
        }
        binding.dateButton.text = label
    }

    private fun onAddStepsClicked() {
        val rawInput = binding.stepsInput.text.toString().trim()
        val totalSteps = rawInput.toLongOrNull()

        if (totalSteps == null || totalSteps <= 0) {
            Toast.makeText(this, "Enter a whole number of steps greater than 0", Toast.LENGTH_SHORT).show()
            return
        }

        binding.addStepsButton.isEnabled = false
        lifecycleScope.launch {
            try {
                val granted = healthConnectClient.permissionController.getGrantedPermissions()
                if (!granted.containsAll(permissions)) {
                    binding.resultText.text = "Grant Health Connect permissions first."
                    return@launch
                }

                val records = buildStepsRecords(selectedDate, totalSteps)
                healthConnectClient.insertRecords(records)

                binding.resultText.text =
                    "Inserted $totalSteps steps for $selectedDate across ${records.size} record(s)."
                refreshTodayTotal()
            } catch (e: Exception) {
                binding.resultText.text = "Failed to insert steps: ${e.message}"
            } finally {
                binding.addStepsButton.isEnabled = true
            }
        }
    }

    /**
     * Splits [totalSteps] into one or more non-overlapping [StepsRecord]s spread evenly across
     * [date]. Health Connect rejects any single record with a count above 1,000,000 and rejects
     * overlapping step intervals from the same app, so large totals are broken into back-to-back
     * time windows covering the day (clamped to "now" if the date is today).
     */
    private fun buildStepsRecords(date: LocalDate, totalSteps: Long): List<StepsRecord> {
        val zoneId = ZoneId.systemDefault()
        val dayStartZoned = date.atStartOfDay(zoneId)
        val midnightNextDay = dayStartZoned.plusDays(1)
        val now = ZonedDateTime.now(zoneId)
        val dayEndZoned = if (midnightNextDay.isBefore(now)) midnightNextDay else now

        val dayStart = dayStartZoned.toInstant()
        val dayEnd = if (dayEndZoned.toInstant().isAfter(dayStart)) {
            dayEndZoned.toInstant()
        } else {
            dayStart.plusSeconds(60)
        }

        val segmentCount = ((totalSteps + maxStepsPerRecord - 1) / maxStepsPerRecord)
            .coerceAtLeast(1)
            .toInt()

        val totalNanos = Duration.between(dayStart, dayEnd).toNanos().coerceAtLeast(segmentCount.toLong())
        val segmentNanos = totalNanos / segmentCount

        val baseStepsPerSegment = totalSteps / segmentCount
        var remainder = totalSteps % segmentCount

        val records = mutableListOf<StepsRecord>()
        var segmentStart = dayStart
        val zoneOffset = zoneId.rules.getOffset(Instant.now())

        for (i in 0 until segmentCount) {
            val isLast = i == segmentCount - 1
            val segmentEnd = if (isLast) dayEnd else segmentStart.plusNanos(segmentNanos)

            var stepsForSegment = baseStepsPerSegment
            if (remainder > 0) {
                stepsForSegment += 1
                remainder -= 1
            }

            if (stepsForSegment > 0 && segmentEnd.isAfter(segmentStart)) {
                records.add(
                    StepsRecord(
                        startTime = segmentStart,
                        startZoneOffset = zoneOffset,
                        endTime = segmentEnd,
                        endZoneOffset = zoneOffset,
                        count = stepsForSegment,
                        metadata = Metadata.manualEntry(),
                    )
                )
            }
            segmentStart = segmentEnd
        }
        return records
    }

    private fun refreshTodayTotal() {
        lifecycleScope.launch {
            try {
                val zoneId = ZoneId.systemDefault()
                val start = LocalDate.now().atStartOfDay(zoneId).toInstant()
                val end = Instant.now()
                val response = healthConnectClient.aggregate(
                    AggregateRequest(
                        metrics = setOf(StepsRecord.COUNT_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(start, end),
                    )
                )
                val total = response[StepsRecord.COUNT_TOTAL] ?: 0L
                binding.statusText.text = "Today's total steps in Health Connect: $total"
            } catch (e: Exception) {
                binding.statusText.text = "Permissions granted. (Could not read today's total: ${e.message})"
            }
        }
    }
}
