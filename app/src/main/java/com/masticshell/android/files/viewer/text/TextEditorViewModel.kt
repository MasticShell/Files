/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.content.Context
import android.os.Parcelable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.provider.common.readAllBytes
import com.masticshell.android.files.provider.common.size
import com.masticshell.android.files.util.ActionState
import com.masticshell.android.files.util.DataState
import com.masticshell.android.files.util.isFinished
import com.masticshell.android.files.util.isReady
import com.masticshell.android.files.util.toError
import com.masticshell.android.files.util.toLoading
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class TextEditorViewModel(initialFile: Path?) : ViewModel() {
    private class BytesPayload(
        val bytes: ByteArray,
        val predecodedText: String? = null,
        val predecodedEncoding: Charset? = null
    )

    private val _file = MutableStateFlow(initialFile)
    val file = _file.asStateFlow()

    private val _bytesState = MutableStateFlow<DataState<BytesPayload>>(
        if (initialFile == null) {
            DataState.Success(BytesPayload(ByteArray(0), "", StandardCharsets.UTF_8))
        } else {
            DataState.Loading()
        }
    )

    var pendingCloseAfterSave: Boolean = false

    private var loadJob: Job? = null
    private var reloadJob: Job? = null

    init {
        if (initialFile != null) {
            viewModelScope.launch {
                loadJob = launch {
                    mapFileToBytesState(initialFile)
                    if (isActive) {
                        loadJob = null
                    }
                }
            }
        }
    }

    fun reload() {
        val currentFile = _file.value ?: return
        viewModelScope.launch {
            loadJob?.cancel()?.also { loadJob = null }
            reloadJob?.cancel()?.also { reloadJob = null }
            reloadJob = launch {
                mapFileToBytesState(currentFile)
                if (isActive) {
                    reloadJob = null
                }
            }
        }
    }

    private suspend fun mapFileToBytesState(file: Path) {
        _bytesState.value = _bytesState.value.toLoading()
        try {
            val bytes = runInterruptible(Dispatchers.IO) {
                val size = file.size()
                if (size > MAX_FILE_SIZE) {
                    throw IOException("File size $size is too large")
                }
                file.readAllBytes()
            }
            currentCoroutineContext().ensureActive()
            _bytesState.value = DataState.Success(BytesPayload(bytes))
        } catch (e: CancellationException) {
            e.printStackTrace()
        } catch (e: Exception) {
            _bytesState.value = _bytesState.value.toError(e)
        }
    }

    val encoding = MutableStateFlow(StandardCharsets.UTF_8)

    private val _textState = MutableStateFlow<DataState<String>>(
        if (initialFile == null) DataState.Success("") else DataState.Loading()
    )
    val textState = _textState.asStateFlow()

    init {
        viewModelScope.launch {
            _bytesState.combine(encoding) { bytesState, encoding -> bytesState to encoding }
                .collectLatest { (bytesState, encoding) ->
                    when (bytesState) {
                        is DataState.Loading -> _textState.value = _textState.value.toLoading()
                        is DataState.Success -> {
                            val payload = bytesState.data
                            if (payload.predecodedText != null &&
                                payload.predecodedEncoding == encoding
                            ) {
                                _textState.value = DataState.Success(payload.predecodedText)
                            } else {
                                _textState.value = _textState.value.toLoading()
                                try {
                                    val text = withContext(Dispatchers.Default) {
                                        String(payload.bytes, encoding)
                                    }
                                    currentCoroutineContext().ensureActive()
                                    _textState.value = DataState.Success(text)
                                } catch (e: CancellationException) {
                                    e.printStackTrace()
                                } catch (e: Exception) {
                                    _textState.value = _textState.value.toError(e)
                                }
                            }
                        }
                        is DataState.Error ->
                            _textState.value = _textState.value.toError(bytesState.throwable)
                    }
                }
        }
    }

    val isTextChanged = MutableStateFlow(false)

    private val _writeFileState =
        MutableStateFlow<ActionState<Pair<Path, String>, Unit>>(ActionState.Ready())
    val writeFileState = _writeFileState.asStateFlow()

    fun writeFile(path: Path, text: String, context: Context) {
        viewModelScope.launch {
            if (!_writeFileState.value.isReady) {
                return@launch
            }
            val argument = path to text
            val usedEncoding = encoding.value
            _writeFileState.value = ActionState.Running(argument)
            val bytes = withContext(Dispatchers.Default) {
                text.toByteArray(usedEncoding)
            }
            FileJobService.write(path, bytes, context) { successful ->
                if (successful) {
                    loadJob?.cancel()?.also { loadJob = null }
                    reloadJob?.cancel()?.also { reloadJob = null }
                    _file.value = path
                    _bytesState.value = DataState.Success(
                        BytesPayload(bytes, text, usedEncoding)
                    )
                }
                _writeFileState.value = if (successful) {
                    ActionState.Success(argument, Unit)
                } else {
                    // The error will be toasted by service so we should never show it in UI, but we
                    // need a non-null value here.
                    ActionState.Error(argument, Throwable())
                }
            }
        }
    }

    fun finishWritingFile() {
        viewModelScope.launch {
            check(_writeFileState.value.isFinished)
            _writeFileState.value = ActionState.Ready()
        }
    }

    private var editTextSavedState: Parcelable? = null

    fun setEditTextSavedState(editTextSavedState: Parcelable?) {
        this.editTextSavedState = editTextSavedState
    }

    fun removeEditTextSavedState(): Parcelable? {
        val savedState = editTextSavedState
        editTextSavedState = null
        return savedState
    }

    companion object {
        private const val MAX_FILE_SIZE = 1024 * 1024.toLong()
    }
}
