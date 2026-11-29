package com.unified.health.secret.api

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/**
 * Declares the `Set<SecretAuth>` multibinding that sealed implementations populate with
 * `@Binds @IntoSet`. Kept in the plaintext API module so the app graph stays valid even when no
 * implementation is present (the stub still contributes one, with zero capabilities).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SecretProtocolApiModule {
    @Multibinds abstract fun secretAuths(): Set<SecretAuth>
}
