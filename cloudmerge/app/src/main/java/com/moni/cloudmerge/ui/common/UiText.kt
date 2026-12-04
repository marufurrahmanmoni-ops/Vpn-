package com.moni.cloudmerge.ui.common

import android.content.Context
import androidx.annotation.StringRes

/**
 * Text produced by a ViewModel. Resource ids are resolved by the screen with the activity's
 * context, so messages follow the in-app language (English / Bengali).
 */
sealed interface UiText {
    data class Raw(val text: String) : UiText
    class Res(@StringRes val id: Int, vararg val args: Any) : UiText

    fun resolve(context: Context): String = when (this) {
        is Raw -> text
        is Res -> context.getString(id, *args)
    }

    companion object {
        fun of(t: Throwable): UiText = Raw(t.message ?: t.javaClass.simpleName)
    }
}
