package com.example.actions

import com.example.data.ActionType
import com.example.data.AgentActionStep
import com.example.data.SaraRepository

/**
 * Shared single-source-of-truth executor for device and memory actions used by both
 * SaraViewModel (in-app) and SaraForegroundService (edge-docked floating capsule).
 */
class ActionCoordinator(
    private val repository: SaraRepository,
    val executor: DeviceActionExecutor
) {
    suspend fun executeStep(
        step: AgentActionStep,
        confirmed: Boolean = false
    ): ActionResult? {
        return when (step.actionType) {
            ActionType.NONE -> null
            ActionType.SAVE_MEMORY -> {
                if (step.target.isBlank()) return null
                val title = step.memoryTitle.ifBlank { step.target.take(30) }
                repository.saveMemory(title, step.target, step.memoryCategory)
                repository.logAction(step.actionType, title, "executed")
                ActionResult(true, title)
            }
            ActionType.DELETE_MEMORY -> {
                val removed = repository.deleteMemoryByQuery(step.target)
                val label = removed ?: step.target
                repository.logAction(step.actionType, label, if (removed != null) "executed" else "failed")
                ActionResult(removed != null, label)
            }
            ActionType.CALL -> runAndLog(step.actionType, confirmed) {
                executor.placeCall(step.target)
            }
            ActionType.WHATSAPP -> runAndLog(step.actionType, confirmed) {
                executor.sendWhatsApp(step.target, step.messageBody)
            }
            ActionType.SMS -> runAndLog(step.actionType, confirmed) {
                executor.sendSms(step.target, step.messageBody)
            }
            ActionType.YOUTUBE -> runAndLog(step.actionType, confirmed) {
                executor.playYouTube(step.target)
            }
            ActionType.SEARCH -> runAndLog(step.actionType, confirmed) {
                executor.searchBrowser(step.target)
            }
            ActionType.OPEN_URL -> runAndLog(step.actionType, confirmed) {
                executor.openUrl(step.target)
            }
            ActionType.SET_ALARM -> runAndLog(step.actionType, confirmed) {
                executor.setAlarm(step.target, step.messageBody)
            }
            ActionType.SET_TIMER -> runAndLog(step.actionType, confirmed) {
                executor.setTimer(step.target, step.messageBody)
            }
            ActionType.FLASHLIGHT -> runAndLog(step.actionType, confirmed) {
                executor.setFlashlight(step.target)
            }
            ActionType.VOLUME -> runAndLog(step.actionType, confirmed) {
                executor.adjustVolume(step.target)
            }
            ActionType.CALENDAR_EVENT -> runAndLog(step.actionType, confirmed) {
                executor.createCalendarEvent(
                    title = step.target,
                    description = step.messageBody,
                    startTimeIso = step.startTimeIso,
                    durationMinutes = step.durationMinutes
                )
            }
            ActionType.NOTE_SHARE -> runAndLog(step.actionType, confirmed) {
                executor.shareNote(step.target, step.messageBody)
            }
            ActionType.OPEN_APP -> runAndLog(step.actionType, confirmed) {
                executor.openAppByName(step.target)
            }
        }
    }

    private suspend fun runAndLog(
        actionType: ActionType,
        confirmed: Boolean,
        block: () -> ActionResult
    ): ActionResult {
        val result = block()
        val statusLabel = when {
            result.success && confirmed -> "confirmed"
            result.success -> "executed"
            else -> "failed"
        }
        repository.logAction(actionType, result.detail, statusLabel)
        return result
    }
}
