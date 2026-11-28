package com.unified.health.driver.coros.codec.sync

/** `sync_mode` byte of a cmd 124 block request (`B_sync_dataformats.md` §1.4 [V]). */
internal enum class CorosSyncMode(val wireValue: Int) {
    AUTO_BACKGROUND(0),
    MANUAL(1),
    AUTO_FOREGROUND(2),
    AUTO_SPORTING(3),
}
