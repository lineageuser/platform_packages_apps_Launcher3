/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.uioverrides.touchcontrollers

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.Utilities.EDGE_NAV_BAR
import com.android.launcher3.Utilities.debugLog
import com.android.launcher3.Utilities.isRtl
import com.android.launcher3.anim.AnimatorPlaybackController
import com.android.launcher3.touch.SingleAxisSwipeDetector
import com.android.launcher3.util.TouchController
import com.android.quickstep.views.RecentsLockedTasks
import com.android.quickstep.views.RecentsView
import com.android.quickstep.views.RecentsViewContainer
import com.android.quickstep.views.TaskView
import java.util.function.Consumer
import kotlin.math.exp
import kotlin.math.ln

/** Touch controller which handles pulling task view cards down to lock them in recents. */
class TaskViewLaunchTouchController<CONTAINER>
@JvmOverloads
constructor(
    private val container: CONTAINER,
    private val onAnimationCreatedCallback: Consumer<AnimatorPlaybackController>? = null,
) : TouchController, SingleAxisSwipeDetector.Listener
    where CONTAINER : Context, CONTAINER : RecentsViewContainer {
    private val recentsView: RecentsView<*, *> = container.getOverviewPanel()
    private val detector: SingleAxisSwipeDetector =
        SingleAxisSwipeDetector(
            container as Context,
            this,
            recentsView.pagedOrientationHandler.upDownSwipeDirection,
        )
    private val isRtl = isRtl(container.resources)
    private val downDirection = recentsView.pagedOrientationHandler.getDownDirection(isRtl)

    private var taskBeingDragged: TaskView? = null
    private var isDragging = false
    private var verticalFactor: Int = 0
    private var canInterceptTouch = false

    private fun canInterceptTouch(ev: MotionEvent): Boolean =
        when {
            // Don't intercept swipes on the nav bar, as user might be trying to go home during a
            // task dismiss animation.
            (ev.edgeFlags and EDGE_NAV_BAR) != 0 -> {
                debugLog(TAG, "Not intercepting edge swipe on nav bar.")
                false
            }

            !recentsView.shouldSwipeDownLaunchTaskView(taskBeingDragged) -> {
                // Already logged in RecentsViewUtils.
                false
            }

            else -> true
        }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (
            (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) &&
                !isDragging
        ) {
            clearState()
        }
        if (ev.action == MotionEvent.ACTION_DOWN) {
            canInterceptTouch = onActionDown(ev)
            if (!canInterceptTouch) {
                clearState()
                return false
            }
        }
        // Ignore other actions if touch intercepting has not been enabled in an ACTION_DOWN event.
        if (!canInterceptTouch) {
            return false
        }
        onControllerTouchEvent(ev)
        val downDirectionIsNegative = downDirection == SingleAxisSwipeDetector.DIRECTION_NEGATIVE
        val wasInitialTouchDown =
            (downDirectionIsNegative && !detector.wasInitialTouchPositive()) ||
                (!downDirectionIsNegative && detector.wasInitialTouchPositive())
        return detector.isDraggingState && wasInitialTouchDown
    }

    override fun onControllerTouchEvent(ev: MotionEvent) = detector.onTouchEvent(ev)

    private fun onActionDown(ev: MotionEvent): Boolean {
        taskBeingDragged =
            recentsView.taskViews
                .firstOrNull {
                    recentsView.isTaskViewVisible(it) && container.dragLayer.isEventOverView(it, ev)
                }
                ?.also {
                    verticalFactor =
                        recentsView.pagedOrientationHandler.getTaskDragDisplacementFactor(isRtl)
                }
        if (!canInterceptTouch(ev)) {
            return false
        }
        detector.setDetectableScrollConditions(downDirection, /* ignoreSlop= */ false)
        return true
    }

    // Pulling a card down locks / unlocks its app in recents instead of launching it.
    private var lockThreshold = 0f
    private var maxTranslation = 0f
    // Finger travel the card was already pulled by when it was caught on its way back
    private var initialPull = 0f
    private var lockArmed = false
    // Several cards may be on their way back at once
    private val returnSprings = mutableMapOf<TaskView, SpringAnimation>()

    override fun onDragStart(start: Boolean, startDisplacement: Float) {
        val taskBeingDragged = taskBeingDragged ?: return
        debugLog(TAG, "Handling lock drag.")
        // Another card still on its way back goes on
        returnSprings[taskBeingDragged]?.cancel()
        isDragging = true
        lockArmed = false
        val height =
            recentsView.pagedOrientationHandler.getSecondaryDimension(taskBeingDragged).toFloat()
        lockThreshold = height * LOCK_THRESHOLD_FRACTION
        maxTranslation = maxOf(1f, height * MAX_TRANSLATION_FRACTION)
        val current =
            taskBeingDragged.secondaryDismissTranslationProperty.get(taskBeingDragged) *
                verticalFactor
        initialPull = translationToPull(current)
        taskBeingDragged.translationZ = taskBeingDragged.styleTranslationZ + TaskView.DISMISS_Z_LIFT
    }

    override fun onDrag(displacement: Float): Boolean {
        val taskBeingDragged = taskBeingDragged ?: return true
        val pull = maxOf(0f, displacement * verticalFactor + initialPull)
        setPullTranslation(taskBeingDragged, pullToTranslation(pull) * verticalFactor)
        // Disarms a bit higher than it arms, so a still finger doesn't toggle it back and forth
        val armed = pull >= if (lockArmed) lockThreshold * DISARM_FRACTION else lockThreshold
        if (armed != lockArmed) {
            lockArmed = armed
            taskBeingDragged.performHapticFeedback(
                if (armed) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                else HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE
            )
        }
        return true
    }

    override fun onDragEnd(velocity: Float) {
        val task = taskBeingDragged ?: return clearState()
        if (lockArmed) {
            RecentsLockedTasks.toggle(container, task)
            task.refreshLockState()
        }
        val from = task.secondaryDismissTranslationProperty.get(task)
        // The card moves slower than the finger the further it is pulled
        val slope = (1f - from * verticalFactor / maxTranslation).coerceIn(0f, 1f)
        val animation =
            SpringAnimation(FloatValueHolder(from)).apply {
                spring =
                    SpringForce(0f).setStiffness(RETURN_STIFFNESS).setDampingRatio(RETURN_DAMPING)
                // The detector reports px/ms
                setStartVelocity(velocity * 1000f * slope)
            }
        // What the card was last moved to by the spring
        var lastValue = from
        animation.addUpdateListener { spring, value, _ ->
            // The card was reset or recycled meanwhile, moving it on would displace another state
            if (task.secondaryDismissTranslationProperty.get(task) != lastValue) {
                spring.cancel()
            } else if (!task.isAttachedToWindow) {
                task.secondaryDismissTranslationProperty.setValue(task, 0f)
                spring.cancel()
            } else {
                setPullTranslation(task, value)
                lastValue = value
            }
        }
        animation.addEndListener { _, _, _, _ ->
            if (returnSprings[task] === animation) returnSprings.remove(task)
            // Not when the card was caught again
            if (taskBeingDragged !== task || !isDragging) {
                task.translationZ = task.styleTranslationZ
            }
        }
        returnSprings.put(task, animation)?.cancel()
        animation.start()
        clearState()
    }

    /** Rubber band: the card sticks to the finger at first, then follows it less and less. */
    private fun pullToTranslation(pull: Float) = maxTranslation * (1f - exp(-pull / maxTranslation))

    private fun translationToPull(translation: Float): Float {
        val fraction = (translation / maxTranslation).coerceIn(0f, 0.99f)
        return -maxTranslation * ln(1f - fraction)
    }

    /** Moves the card, and the live app surface with it when the card is a live tile. */
    private fun setPullTranslation(taskView: TaskView, value: Float) {
        taskView.secondaryDismissTranslationProperty.setValue(taskView, value)
        if (taskView.isRunningTask && recentsView.enableDrawingLiveTile) {
            recentsView.runActionOnRemoteHandles { remoteTargetHandle ->
                remoteTargetHandle.taskViewSimulator.taskSecondaryTranslation.value = value
            }
            recentsView.redrawLiveTile()
        }
    }

    override fun onTouchControllerDestroyed() {
        returnSprings.values.toList().forEach { it.cancel() }
    }

    private fun clearState() {
        detector.finishedScrolling()
        detector.setDetectableScrollConditions(0, false)
        taskBeingDragged = null
        isDragging = false
        lockArmed = false
    }

    companion object {
        private const val TAG = "TaskViewLaunchTouchController"
        private const val LOCK_THRESHOLD_FRACTION: Float = 0.25f
        private const val DISARM_FRACTION: Float = 0.85f
        private const val MAX_TRANSLATION_FRACTION: Float = 0.25f
        private const val RETURN_STIFFNESS: Float = 500f
        private const val RETURN_DAMPING: Float = 0.9f
    }
}
