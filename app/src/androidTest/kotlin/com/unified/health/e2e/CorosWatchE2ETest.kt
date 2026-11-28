package com.unified.health.e2e

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.unified.health.core.demo.virtual.coros.CorosVirtualWatchIdentity
import com.unified.health.core.model.WearableVendor
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Test

/**
 * The real COROS driver (`:driver:coros`, V2 transport + the cmd 124/125/186 sync engine) against
 * the simulated watch from `:core:demo` (`CorosVirtualWatch`), the same mechanism
 * [GarminWatchE2ETest]/[ZeppWatchE2ETest]/[HuaweiWatchE2ETest] already use for their brands: scan →
 * recognised as Coros (name-table match) → pair (CONNECT_BOND, no credential) → connected (battery/
 * firmware/model, and — specific to this flow — the Device Detail "Capabilities" card proving the
 * debug-only history-sync hold-back flag ([com.unified.health.driver.coros] `CorosHoldBackFlag`,
 * D-112) is *on* here) → sync (one synthetic sport file over cmd 124/125 block transfer + one
 * synthetic daily blob, both with real CRC16/JAMCRC checks) → Home's metric cards show steps, heart
 * rate, resting heart rate, HRV, SpO2, stress and sleep stages with Coros source attribution →
 * Activity shows the synced running workout → live heart rate (cmd 204/205 `HRM_BROADCAST`) updates
 * the Heart rate card → unpair.
 */
@HiltAndroidTest
class CorosWatchE2ETest : E2EBase() {

    private val watch = CorosVirtualWatchIdentity.ADDRESS
    private val name = CorosVirtualWatchIdentity.NAME
    private val card = hasAnyAncestor(hasTestTag("paired_$watch"))

    @Test
    fun pairSyncAndUnpairCorosWatch() {
        val report = report("CorosWatchE2ETest")
        skipOnboarding()

        // 50: between Garmin (40) and the existing Standard-watch flow (60) — not yet used by any
        // other E2E test (see every `report.flow(<n>` across app/src/androidTest/.../e2e/*.kt).
        report.flow(50, "coros-watch", "Coros watch (driver:coros, V2 transport + sync engine)") {
            step("scan", "Open Devices, tap Scan", "$name is listed as ${WearableVendor.COROS.displayName}") {
                clickTag("nav_DEVICES")
                clickTag("onboarding_scan_button")
                waitForTag("discovered_$watch", timeoutMs = 20_000)
                waitFor(hasText(name) and hasAnyAncestor(hasTestTag("discovered_$watch")), what = "watch name")
                waitFor(
                    hasText(WearableVendor.COROS.displayName, substring = true) and hasAnyAncestor(hasTestTag("discovered_$watch")),
                    what = "Coros vendor label",
                )
            }
            step("connected", "Tap Pair", "No credential asked; CONNECT_BOND completes with battery and firmware") {
                clickTag("pair_$watch")
                waitForTag("paired_$watch")
                waitFor(hasText("Connected") and card, timeoutMs = 20_000, what = "Connected chip")
                waitFor(hasText("${CorosVirtualWatchIdentity.BATTERY_PERCENT}%") and card, what = "battery level")
                waitFor(hasText(CorosVirtualWatchIdentity.FIRMWARE, substring = true) and card, what = "firmware version")
            }
            step(
                "capabilities",
                "⋮ › Device settings",
                "About this device shows model/firmware/battery; Capabilities lists battery, live heart rate and " +
                    "history sync all Supported — the debug-only hold-back flag (D-112) is on here",
            ) {
                clickTag("more_$watch")
                waitForTag("device_settings_menu_item")
                clickTag("device_settings_menu_item")
                waitForTag("device_detail")
                // `InfoRow`/the capability `ListItem`s don't merge their child text/icon into their own
                // node (not clickable), so the testTag and the value live on different semantics nodes —
                // same `hasAnyAncestor` pattern Garmin/Huawei/Zepp's own E2E tests already use.
                waitFor(hasText(CorosVirtualWatchIdentity.MODEL, substring = true) and hasAnyAncestor(hasTestTag("about_model")), what = "about-model row")
                waitFor(hasText(CorosVirtualWatchIdentity.FIRMWARE, substring = true) and hasAnyAncestor(hasTestTag("about_firmware")), what = "about-firmware row")
                waitFor(hasText("${CorosVirtualWatchIdentity.BATTERY_PERCENT}%", substring = true) and hasAnyAncestor(hasTestTag("about_battery")), what = "about-battery row")
                compose.onNodeWithTag("capabilities").performScrollTo()
                // A supported capability renders a `CheckCircle` icon (content description "Supported"),
                // not a `Text` — only the *unsupported* branch is `Text("Not supported")`.
                listOf("capability_BATTERY_LEVEL", "capability_LIVE_HEART_RATE", "capability_HISTORY_SYNC").forEach { tag ->
                    waitFor(hasContentDescription("Supported", substring = true) and hasAnyAncestor(hasTestTag(tag)), what = "$tag Supported")
                }
                device.pressBack()
                waitForTag("paired_$watch")
            }
            step("synced", "Tap \"Sync now\"", "cmd 186 header query + cmd 124/125 block transfer complete; \"Last sync\" shows a time") {
                waitFor(hasTestTag("sync_$watch") and SemanticsMatcher.keyNotDefined(SemanticsProperties.Disabled), timeoutMs = 30_000, what = "Sync now enabled")
                compose.onNodeWithTag("sync_$watch", useUnmergedTree = true).performClick()
                waitFor(hasTestTag("sync_$watch") and SemanticsMatcher.keyNotDefined(SemanticsProperties.Disabled), timeoutMs = 30_000, what = "sync finished")
                waitGone(hasTestTag("last_sync_$watch") and hasText("never", substring = true), 30_000)
            }
            step("summary", "Open Summary", "Heart rate and steps metric cards show synced values") {
                clickTag("nav_HOME")
                waitForTag("summary_list")
                compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag("card_HEART_RATE"))
                waitFor(hasTestTag("card_HEART_RATE") and hasContentDescription("bpm", substring = true), what = "heart rate value")
                compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag("card_STEPS"))
                waitFor(hasTestTag("card_STEPS") and hasContentDescription("steps", substring = true), what = "steps value")
            }
            step("steps-source", "Open Steps, tap \"Show all data\"", "A daily row is attributed to the Coros watch by name and brand") {
                compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag("card_STEPS"))
                clickTag("card_STEPS")
                waitForTag("metric_header")
                compose.onNodeWithTag("show_all_data").performScrollTo()
                clickTag("show_all_data")
                waitForTag("data_row_0")
                waitForText(name)
                waitForText(WearableVendor.COROS.displayName, substring = true)
            }
            step(
                "health-feed",
                "Back twice, Home metrics → resting HR / HRV / SpO2 / stress cards",
                "Every metric the daily blob carries (tag 10 + tag 8 RHM/stress) has a value",
            ) {
                // There is no separate "Health" tab/feed screen any more: every metric card
                // (`card_<METRIC>`, grid or list view) lives directly in Home's own `summary_list`.
                device.pressBack()
                device.pressBack()
                waitForTag("summary_list")
                listOf("card_RESTING_HEART_RATE", "card_HRV", "card_SPO2", "card_STRESS").forEach { tag ->
                    compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag(tag))
                    clickTag(tag)
                    waitFor(hasTestTag("metric_header") and !hasContentDescription("No data"), what = "$tag header with data")
                    device.pressBack()
                    waitForTag("summary_list")
                }
            }
            step("sleep", "Home → Sleep card › D", "Sleep stages (tag 4) from the daily blob render as a hypnogram") {
                compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag("card_SLEEP"))
                clickTag("card_SLEEP")
                clickTag("range_DAY")
                waitForTag("sleep_stage_chart")
                device.pressBack()
                waitForTag("summary_list")
            }
            step(
                "live-hr",
                "Home → Heart rate card",
                "The cmd 204/205 HRM_BROADCAST stream keeps the card marked live",
            ) {
                compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag("card_HEART_RATE"))
                waitFor(
                    hasTestTag("card_HEART_RATE") and hasContentDescription(", live", substring = true),
                    timeoutMs = 20_000,
                    what = "live heart rate indicator",
                )
            }
            step("workout", "Activity tab", "The synced running workout (block 128/129, GPS and HR frequency) appears") {
                clickTag("nav_ACTIVITY")
                waitForText("Running", substring = true)
            }
            step("unpair", "Devices › ⋮ › Unpair › confirm", "Watch removed; synced data from it is kept") {
                clickTag("nav_DEVICES")
                clickTag("more_$watch")
                waitForTag("unpair_menu_item")
                clickTag("unpair_menu_item")
                waitForText("Unpair $name?")
                clickTag("confirm_unpair")
                waitGone(hasTestTag("paired_$watch"))
                clickTag("nav_HOME")
                compose.onNodeWithTag("summary_list").performScrollToNode(hasTestTag("card_HEART_RATE"))
                waitFor(hasTestTag("card_HEART_RATE") and hasContentDescription("bpm", substring = true), what = "kept heart rate")
            }
        }
    }
}
