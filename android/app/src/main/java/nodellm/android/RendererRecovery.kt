package nodellm.android

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Native screen shown when the page's renderer keeps crashing; it never reloads by itself. */
object RendererRecovery {
    fun errorScreen(context: Context, onReload: () -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.WHITE)
        setPadding(48, 48, 48, 48)
        addView(TextView(context).apply {
            text = "The page stopped several times in a row. The node keeps running; reload the page to continue."
            textSize = 16f
            gravity = Gravity.CENTER
        })
        addView(Button(context).apply { text = "Reload"; setOnClickListener { onReload() } })
    }
}
