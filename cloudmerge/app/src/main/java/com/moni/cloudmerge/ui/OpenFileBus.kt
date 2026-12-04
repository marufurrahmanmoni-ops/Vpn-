package com.moni.cloudmerge.ui

import com.moni.cloudmerge.domain.model.FileItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Hands the file to open (and its siblings for the gallery) to the viewer screen. */
@Singleton
class OpenFileBus @Inject constructor() {
    private val _current = MutableStateFlow<FileItem?>(null)
    val current: StateFlow<FileItem?> = _current
    fun open(item: FileItem) { _current.value = item }
}
