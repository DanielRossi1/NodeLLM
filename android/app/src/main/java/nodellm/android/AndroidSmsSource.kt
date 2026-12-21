package nodellm.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import nodellm.gateway.BuiltinService
import nodellm.gateway.ServiceUnavailable
import nodellm.gateway.SmsSource

/**
 * Opens the phone's messaging app with the recipient and text prefilled (ACTION_SENDTO with an smsto: URI and "sms_body").
 * The person presses Send there: the app holds no SEND_SMS permission and sends nothing itself. The app must be visible, since
 * Android refuses to start an activity for a background app. The messaging app is found by intent, never by package name.
 * The number and text are never logged.
 */
internal class AndroidSmsSource(
    private val context: Context,
    private val permissions: AndroidServicePermissions,
    private val isVisible: () -> Boolean,
) : SmsSource {
    override fun openDraft(number: String, body: String) = permissions.guarded(BuiltinService.SMS) {
        if (!isVisible()) throw ServiceUnavailable("Open NodeLLM on the phone to write a message.")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number)))
            .putExtra("sms_body", body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) throw ServiceUnavailable(NO_MESSAGING_APP)
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { throw ServiceUnavailable(NO_MESSAGING_APP) }
    }

    private companion object {
        const val NO_MESSAGING_APP = "No messaging app on this phone handles text message drafts."
    }
}
