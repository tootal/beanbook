package io.github.pintofi.beanbook.app.update

import androidx.compose.runtime.Composable

/**
 * Nothing, in the Play edition.
 *
 * Google Play delivers this edition's updates, and an app that could fetch and install a build
 * around the store is exactly what the policy forbids (docs/distribution.md 2.1, D3). The expert
 * edition's row is in `src/expert` and nowhere else; this stub is what the shared About screen
 * compiles against here.
 */
@Composable
internal fun UpdateEntry() = Unit
