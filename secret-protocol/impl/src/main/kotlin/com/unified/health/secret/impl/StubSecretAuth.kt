package com.unified.health.secret.impl

import com.unified.health.core.model.WearableVendor
import com.unified.health.secret.api.SecretAuth
import com.unified.health.secret.api.SecretAuthCapability
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Placeholder contribution until the sealed bundle is unsealed into this module.
 *
 * It advertises zero capabilities, so `Set<SecretAuth>.select(...)` never returns it; it only
 * proves the DI wiring. The real implementation (encrypted, outside this source tree) replaces or
 * accompanies it and is the only place protocol logic may live.
 */
@Singleton
class StubSecretAuth @Inject constructor() : SecretAuth {
    override val vendors: Set<WearableVendor> = WearableVendor.entries.toSet()
    override val implementationId: String = "stub"
    override val priority: Int = 0
    override val capabilities: Set<SecretAuthCapability> = emptySet()
}

/** Binds the stub into the [SecretAuth] set; the sealed bundle adds its own modules the same way. */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class StubSecretAuthModule {
    @Binds @IntoSet abstract fun bind(impl: StubSecretAuth): SecretAuth
}
