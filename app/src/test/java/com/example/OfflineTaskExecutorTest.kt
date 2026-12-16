package com.example

import com.example.domain.OfflineTaskExecutor
import com.example.domain.TaskExecutionResult
import com.example.model.TaskActionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OfflineTaskExecutorTest {

    private lateinit var executor: OfflineTaskExecutor

    @Before
    fun setup() {
        executor = OfflineTaskExecutor(null)
    }

    @Test
    fun parsesTimerWithMinutesAndLabel() {
        val result = executor.tryExecute("Set a timer for 5 minutes for pasta")
        assertTrue(result is TaskExecutionResult.Handled)
        val handled = result as TaskExecutionResult.Handled
        assertEquals(TaskActionType.TIMER, handled.taskInfo.actionType)
        assertEquals(300L, handled.newTimerSeconds)
        assertEquals("Pasta", handled.newTimerLabel)
    }

    @Test
    fun parsesArithmeticExpressionOffline() {
        val result = executor.tryExecute("What is 245 * 18?")
        assertTrue(result is TaskExecutionResult.Handled)
        val handled = result as TaskExecutionResult.Handled
        assertEquals(TaskActionType.CALCULATOR, handled.taskInfo.actionType)
        assertTrue(handled.spokenReply.contains("4410"))
    }

    @Test
    fun parsesUnitConversionOffline() {
        val result = executor.tryExecute("Convert 10 miles to km")
        assertTrue(result is TaskExecutionResult.Handled)
        val handled = result as TaskExecutionResult.Handled
        assertEquals(TaskActionType.CONVERSION, handled.taskInfo.actionType)
        assertTrue(handled.spokenReply.contains("16.0934"))
    }

    @Test
    fun parsesQuickNoteOffline() {
        val result = executor.tryExecute("Take a note: buy coffee beans")
        assertTrue(result is TaskExecutionResult.Handled)
        val handled = result as TaskExecutionResult.Handled
        assertEquals(TaskActionType.QUICK_NOTE, handled.taskInfo.actionType)
        assertEquals("buy coffee beans", handled.newNoteText)
    }

    @Test
    fun routesGeneralKnowledgeQuestionToNotATask() {
        val result = executor.tryExecute("Why is the sky blue?")
        assertTrue(result is TaskExecutionResult.NotATask)
    }
}
