package com.portalhacks.frame

import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/**
 * Submit [task] to this [ExecutorService], returning `false` cleanly if the pool has already
 * shut down instead of throwing [RejectedExecutionException].
 */
internal fun ExecutorService.tryExecute(task: () -> Unit): Boolean {
    if (isShutdown) {
        return false
    }
    return try {
        execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }
}
