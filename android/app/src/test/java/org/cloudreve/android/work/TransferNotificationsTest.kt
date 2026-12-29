package org.cloudreve.android.work

import org.junit.Assert.assertEquals
import org.junit.Test

class TransferNotificationsTest {

    @Test
    fun formatsProgressWithAndWithoutSpeed() {
        assertEquals("Starting...", TransferNotifications.formatTransferProgress(0L, 0L, null))
        assertEquals(
            "50% - 512 kB / 1 MB",
            TransferNotifications.formatTransferProgress(512L * 1024L, 1024L * 1024L, null),
        )
        assertEquals(
            "50% - 512 kB / 1 MB - 2 MB/s",
            TransferNotifications.formatTransferProgress(512L * 1024L, 1024L * 1024L, 2L * 1024L * 1024L),
        )
        assertEquals("256 kB", TransferNotifications.formatTransferProgress(256L * 1024L, 0L, null))
    }
}
