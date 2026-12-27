package com.foldersorter.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** USB·외장하드가 꽂히거나 빠질 때 모든 탭의 저장소 목록을 다시 그리라고 알려 줍니다. */
object StorageEvents {
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    fun notifyChanged() {
        _version.value = _version.value + 1L
    }
}
