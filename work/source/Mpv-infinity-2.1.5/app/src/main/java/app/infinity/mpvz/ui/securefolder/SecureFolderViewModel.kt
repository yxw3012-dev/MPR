/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.ui.securefolder

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.infinity.mpvz.R
import app.infinity.mpvz.database.entities.SecureMediaEntity
import app.infinity.mpvz.database.repository.SecureFolderRepository
import app.infinity.mpvz.preferences.SecureFolderPreferences
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent.inject

/**
 * ViewModel driving both the PIN gate and the unlocked grid of [SecureFolderScreen].
 */
class SecureFolderViewModel(
  application: Application,
) : AndroidViewModel(application) {
  val preferences by inject<SecureFolderPreferences>(SecureFolderPreferences::class.java)
  private val repository by inject<SecureFolderRepository>(SecureFolderRepository::class.java)

  companion object {
    private const val TAG = "SecureFolderViewModel"

    fun factory(application: Application): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          SecureFolderViewModel(application)
        }
      }
  }

  // ============================================================================
  // Gate state
  // ============================================================================

  enum class GateStep {
    ENTER_PIN,
    SETUP,
    FORGOT_PIN_QUESTION,
    FORGOT_PIN_NEW_PIN,
  }

  private val _gateStep =
    MutableStateFlow(
      if (preferences.isPinSet()) GateStep.ENTER_PIN else GateStep.SETUP
    )
  val gateStep: StateFlow<GateStep> = _gateStep.asStateFlow()

  private val _gateError = MutableStateFlow<String?>(null)
  val gateError: StateFlow<String?> = _gateError.asStateFlow()

  /** Re-evaluates whether the PIN is set, keeping [gateStep] up-to-date across entries. */
  fun refreshGateStep() {
    _gateError.value = null
    _gateStep.value = if (preferences.isPinSet()) GateStep.ENTER_PIN else GateStep.SETUP
  }

  /** Called from ENTER_PIN. On success the caller (Gate screen) navigates to the grid. */
  fun verifyPin(pin: String): Boolean {
    val ok = preferences.verifyPin(pin)
    _gateError.value = if (ok) null else getApplication<Application>().getString(R.string.secure_folder_error_incorrect_pin)
    return ok
  }

  /**
   * First-time setup: PIN and security question/answer are validated and persisted together in
   * one atomic call — there's no intermediate "pending PIN" state to lose between steps.
   */
  fun submitSetup(
    pin: String,
    question: String,
    answer: String,
  ): Boolean {
    if (pin.length != 4) {
      _gateError.value = getApplication<Application>().getString(R.string.secure_folder_error_pin_min_digits)
      return false
    }
    if (question.isBlank() || answer.isBlank()) {
      _gateError.value = getApplication<Application>().getString(R.string.secure_folder_error_answer_question)
      return false
    }
    preferences.setPin(pin)
    preferences.setSecurityQuestion(question, answer)
    _gateError.value = null
    // Keep gateStep consistent with isPinSet() now that a PIN exists, in case this ViewModel
    // instance is revisited later (see refreshGateStep()) instead of being recreated.
    _gateStep.value = GateStep.ENTER_PIN
    return true
  }

  fun startForgotPinFlow() {
    _gateError.value = null
    _gateStep.value = GateStep.FORGOT_PIN_QUESTION
  }

  fun cancelForgotPinFlow() {
    _gateError.value = null
    _gateStep.value = GateStep.ENTER_PIN
  }

  /** Forgot-PIN flow's last step: persists the new PIN directly, no security question re-ask needed. */
  fun finishForgotPinFlow(pin: String): Boolean {
    if (pin.length != 4) {
      _gateError.value = getApplication<Application>().getString(R.string.secure_folder_error_pin_min_digits)
      return false
    }
    preferences.setPin(pin)
    _gateError.value = null
    _gateStep.value = GateStep.ENTER_PIN
    return true
  }

  fun verifySecurityAnswerForRecovery(answer: String): Boolean {
    val ok = preferences.verifySecurityAnswer(answer)
    if (ok) {
      // Don't clear the old PIN here — it stays valid until finishForgotPinFlow() successfully
      // persists the new one via preferences.setPin(), which overwrites the old hash/salt
      // atomically. Clearing it up front would leave isPinSet() == false if the user backs out
      // or the app is killed on the new-PIN screen, letting anyone set a fresh PIN and open the
      // existing Secure Folder contents.
      _gateError.value = null
      _gateStep.value = GateStep.FORGOT_PIN_NEW_PIN
    } else {
      _gateError.value = getApplication<Application>().getString(R.string.secure_folder_error_recovery_no_match)
    }
    return ok
  }

  // ============================================================================
  // Grid state (hidden media)
  // ============================================================================

  val secureMedia: StateFlow<List<SecureMediaEntity>> =
    repository
      .observeAll()
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  val folders = repository.observeFolders()
    .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
  private val _folderId = MutableStateFlow<Long?>(null)
  private var importFolderId: Long? = null

  fun prepareImport() { importFolderId = _folderId.value?.takeIf { it > 0 } }
  fun openFolder(id: Long?) { clearSelection(); _folderId.value = id }

  private fun folderOperation(block: suspend () -> Unit) {
    viewModelScope.launch {
      try { block() } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _operationResult.value = getApplication<Application>().getString(R.string.private_library_folder_error)
      }
    }
  }
  fun saveFolder(id: Long?, name: String) = folderOperation {
    val validName = name.trim()
    require(validName.isNotEmpty() && validName.length <= 80)
    if (id == null) repository.createFolder(validName) else repository.renameFolder(id, validName)
  }
  fun deleteFolder(id: Long) = folderOperation {
    repository.deleteFolder(id)
    if (_folderId.value == id) openFolder(null)
  }
  fun moveSelected(folderId: Long?) {
    val ids = _selectedIds.value.toList()
    if (ids.isNotEmpty()) folderOperation {
      repository.moveToFolder(ids, folderId)
      clearSelection()
    }
  }

  // A ViewModel cache survives unlock/re-entry. Only new/changed visible files are queued.
  private val metadataRepository by inject<app.infinity.mpvz.database.repository.VideoMetadataCacheRepository>(app.infinity.mpvz.database.repository.VideoMetadataCacheRepository::class.java)
  private val _metadata = MutableStateFlow<Map<String, app.infinity.mpvz.utils.media.MediaInfoOps.VideoMetadata>>(emptyMap())
  val metadata = _metadata.asStateFlow()
  private val metadataVersions = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()
  private var metadataJob: Job? = null
  fun loadMetadata(media: List<SecureMediaEntity>) {
    metadataJob?.cancel()
    metadataJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
      val pending = media.filter { metadataVersions[it.secureFilePath] != (it.fileSize to it.dateHidden) }
      // Update at most four entries per batch instead of holding every result until the end.
      for (batch in pending.chunked(16)) {
        val results = metadataRepository.getOrExtractMetadataBatch(batch.map {
          val file = java.io.File(it.secureFilePath)
          Triple(file, android.net.Uri.fromFile(file), it.fileName)
        })
        _metadata.value = _metadata.value + results
        batch.forEach {
          if (it.secureFilePath in results) metadataVersions[it.secureFilePath] = it.fileSize to it.dateHidden
        }
      }
    }
  }

  val operationProgress = repository.progress

  private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())

  private val _isBusy = MutableStateFlow(false)
  val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()
  private val _isImporting = MutableStateFlow(false)
  val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

  private val _operationResult = MutableStateFlow<String?>(null)
  val operationResult: StateFlow<String?> = _operationResult.asStateFlow()


  fun clearOperationResult() {
    _operationResult.value = null
  }

  fun toggleSelection(id: Long) {
    _selectedIds.value =
      if (_selectedIds.value.contains(id)) {
        _selectedIds.value - id
      } else {
        _selectedIds.value + id
      }
  }

  fun clearSelection() {
    _selectedIds.value = emptySet()
  }

  // ============================================================================
  // Biometric authentication
  // ============================================================================
  fun isBiometricEnabled(): Boolean = preferences.isBiometricEnabled.get()

  fun importDocuments(uris: List<android.net.Uri>) {
    if (uris.isEmpty() || _isBusy.value) return
    _isBusy.value = true
    _isImporting.value = true
    viewModelScope.launch {
      try {
        val result = repository.importDocuments(getApplication(), uris.distinct(), importFolderId)
        _operationResult.value = getApplication<Application>().getString(
          R.string.private_library_import_result,
          result.importedCount,
          result.failedCount,
        ) + if (result.cancelled) " " + getApplication<Application>().getString(R.string.private_library_import_cancelled) else ""
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "Document import failed", e)
        _operationResult.value = getApplication<Application>().getString(R.string.private_library_import_failed)
      } finally {
        _isImporting.value = false
        _isBusy.value = false
      }
    }
  }

  fun deleteSelectedForever() {
    val ids = _selectedIds.value.toList()
    if (ids.isEmpty() || _isBusy.value) return

    viewModelScope.launch {
        _isBusy.value = true
        runCatching {
          val entities = repository.getByIds(ids)
          repository.deleteForever(entities)
        }.onSuccess { result ->
          result
            .onSuccess { batch ->
              _operationResult.value =
                if (batch.failedIds.isEmpty()) {
                  getApplication<Application>().getString(R.string.secure_folder_deleted_success, batch.succeededIds.size)
                } else {
                  getApplication<Application>().getString(R.string.secure_folder_deleted_partial, batch.succeededIds.size, batch.failedIds.size)
                }
            }.onFailure { e ->
              Log.e(TAG, "Delete failed", e)
              _operationResult.value = getApplication<Application>().getString(R.string.secure_folder_delete_failed, e.message ?: "")
            }
        }.onFailure { e ->
          Log.e(TAG, "Delete threw", e)
          _operationResult.value = getApplication<Application>().getString(R.string.secure_folder_delete_failed, e.message ?: "")
        }
        _selectedIds.value = emptySet()
        _isBusy.value = false
      }
  }

  fun cancelCurrentOperation() {
    repository.cancelOperation()
  }
}
