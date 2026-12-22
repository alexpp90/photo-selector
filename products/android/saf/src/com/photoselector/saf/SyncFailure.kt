package com.photoselector.saf

import android.system.ErrnoException
import android.system.OsConstants

/**
 * Tells a flush that failed for real from one the provider cannot do. A copy that cannot be
 * flushed is not a verified copy; a provider with no sync support (an `EINVAL` from `fsync`, no
 * file descriptor) is not a failure.
 */
internal object SyncFailure {

    private val realIoErrors = setOf(OsConstants.EIO, OsConstants.ENOSPC, OsConstants.EDQUOT)

    /**
     * True when [error] (or a cause of it) is an `ErrnoException` whose errno means the data may
     * not be on the storage. `Os.fsync` throws it directly; a failure without an errno (a bare
     * `SyncFailedException`) cannot be told from "cannot sync" and is not a real failure here.
     */
    fun isRealIoFailure(error: Throwable): Boolean =
        generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }
            .take(MAX_CAUSE_DEPTH)
            .any { it is ErrnoException && it.errno in realIoErrors }

    private const val MAX_CAUSE_DEPTH = 8
}
