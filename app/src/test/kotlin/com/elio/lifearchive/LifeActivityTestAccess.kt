package com.elio.lifearchive

import androidx.lifecycle.ViewModelProvider

internal val MainActivity.lifeRuntime: FoundationRuntime
    get() = requireNotNull(ViewModelProvider(this)[AppViewModel::class.java].state.value.runtime)
internal val MainActivity.notes get() = lifeRuntime.notes
internal val MainActivity.preferences get() = lifeRuntime.preferences
internal val MainActivity.library get() = lifeRuntime.library
internal val MainActivity.remote get() = lifeRuntime.remote
internal val MainActivity.readerCache get() = lifeRuntime.readerCache
internal val MainActivity.backup get() = lifeRuntime.backup
internal val MainActivity.sync get() = lifeRuntime.sync
