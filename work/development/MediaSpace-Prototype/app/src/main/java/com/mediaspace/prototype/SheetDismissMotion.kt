package com.mediaspace.prototype

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.*
import kotlinx.coroutines.launch

/** Keep the sheet mounted until its native hide transition has finished. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun rememberSheetDismissMotion(state:SheetState,onDismiss:()->Unit):()->Unit {
  val scope=rememberCoroutineScope()
  val dismiss by rememberUpdatedState(onDismiss)
  var closing by remember{mutableStateOf(false)}
  return {
    if(!closing) {
      closing=true
      scope.launch {
        try {
          state.hide()
          if(!state.isVisible)dismiss()
        } finally {closing=false}
      }
    }
  }
}
