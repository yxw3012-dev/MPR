package app.infinity.mpvz.ui.player

import android.content.Context

/** Integrated full-player controls remain quiet; other build variants retain their existing notices. */
object PlayerToast {
  const val LENGTH_SHORT=android.widget.Toast.LENGTH_SHORT
  const val LENGTH_LONG=android.widget.Toast.LENGTH_LONG
  fun makeText(context:Context,text:CharSequence?,duration:Int):android.widget.Toast =
    if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION)object:android.widget.Toast(context){override fun show(){}}else android.widget.Toast.makeText(context,text,duration)
  fun makeText(context:Context,resId:Int,duration:Int):android.widget.Toast=makeText(context,context.getText(resId),duration)
}
