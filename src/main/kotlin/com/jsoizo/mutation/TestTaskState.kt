package com.jsoizo.mutation

import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.testng.TestNGOptions
import org.gradle.internal.dispatch.Dispatch
import java.lang.reflect.Field

/**
 * Gradle runs a test task only once. After that run, the task has lost its test listeners and the detector that finds
 * JUnit 4 and TestNG tests, and it keeps the executer that a retry plugin added.
 */
internal class TestTaskState private constructor(private val task: AbstractTestTask) {
    private val listeners = AbstractTestTask::class.java.declaredFields
        .filter { it.type.simpleName == "BroadcastSubscriptions" }
        .ifEmpty { throw NoSuchFieldException("BroadcastSubscriptions") }
        .map { it.read(task) }
        .associateWith { subscribedListeners(it).toList() }
    private val executerField = Test::class.java.getDeclaredField("testExecuter")
    private val executer = if (task is Test) executerField.read(task) else null

    fun restore() {
        listeners.forEach { (subscriptions, expected) ->
            (expected - subscribedListeners(subscriptions).toSet()).forEach { addListener(subscriptions, it) }
        }
        if (task is Test) {
            executerField.set(task, executer)
            task.testFrameworkProperty.set(task.testFramework.copyWithFilters(task.filter))
        }
    }

    companion object {
        /** Returns null if the state cannot be restored. */
        fun of(task: AbstractTestTask): TestTaskState? = try {
            // A copy of the options loses a suite that is written in the build script
            val hasInlineSuite = ((task as? Test)?.options as? TestNGOptions)?.suiteXmlBuilder != null
            if (hasInlineSuite) null else TestTaskState(task)
        } catch (_: ReflectiveOperationException) {
            null
        }
    }
}

private fun Field.read(owner: Any): Any? = apply { isAccessible = true }.get(owner)

private fun subscribedListeners(subscriptions: Any?): List<*> =
    checkNotNull(subscriptions).javaClass.getDeclaredField("subscribedListeners").read(subscriptions) as List<*>

private fun addListener(subscriptions: Any?, listener: Any?) {
    val parameter = if (listener is Dispatch<*>) Dispatch::class.java else Any::class.java
    val add = checkNotNull(subscriptions).javaClass.getDeclaredMethod("addListener", parameter)
    add.isAccessible = true
    add.invoke(subscriptions, listener)
}
