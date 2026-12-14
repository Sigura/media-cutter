// androidx.window 1.3.0 (Google Maven only) — the API the app uses.
package androidx.window.layout

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import kotlinx.coroutines.flow.Flow

interface WindowInfoTracker {
    fun windowLayoutInfo(activity: Activity): Flow<WindowLayoutInfo>

    companion object {
        fun getOrCreate(context: Context): WindowInfoTracker = TODO()
    }
}

class WindowLayoutInfo {
    val displayFeatures: List<DisplayFeature> get() = TODO()
}

interface DisplayFeature {
    val bounds: Rect
}

interface FoldingFeature : DisplayFeature {
    val isSeparating: Boolean
    val orientation: Orientation
    val state: State

    class Orientation private constructor() {
        companion object {
            val VERTICAL: Orientation = Orientation()
            val HORIZONTAL: Orientation = Orientation()
        }
    }

    class State private constructor() {
        companion object {
            val FLAT: State = State()
            val HALF_OPENED: State = State()
        }
    }
}
