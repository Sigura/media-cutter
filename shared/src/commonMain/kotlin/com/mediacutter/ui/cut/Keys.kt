package com.mediacutter.ui.cut

import androidx.compose.ui.input.key.KeyEvent

/** A key down the platform repeats because the key is held. */
expect val KeyEvent.isRepeat: Boolean
