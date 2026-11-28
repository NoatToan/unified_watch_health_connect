package com.unified.health.core.demo.virtual.coros.di

import com.unified.health.core.ble.virtual.VirtualDevice
import com.unified.health.core.demo.mode.gatedBy
import com.unified.health.core.demo.virtual.coros.CorosVirtualWatch
import com.unified.health.core.domain.repository.DemoModeController
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.ElementsIntoSet

/**
 * Contributes the simulated COROS watch to `Set<VirtualDevice>` (declared by `:core:ble`'s
 * `BleBindingsModule`), present only in debug/androidTest graphs like the rest of `:core:demo`
 * (docs/DECISIONS.md D-201/D-203). Gated by [DemoModeController] like every other virtual watch, so
 * turning "Demo mode" off in Settings hides it too.
 *
 * No mock *driver* here: the real `CorosDriver` (`:driver:coros`, already on the app's Hilt graph)
 * recognises and authenticates this virtual device like any real COROS watch, same mechanism as
 * [com.unified.health.core.demo.virtual.ZeppVirtualWatch]/`HuaweiVirtualWatch`.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object CorosVirtualModule {
    @Provides
    @ElementsIntoSet
    fun corosVirtualWatch(demoMode: DemoModeController): Set<VirtualDevice> = setOf(CorosVirtualWatch()).gatedBy(demoMode)
}
