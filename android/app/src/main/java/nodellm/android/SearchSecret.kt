package nodellm.android

import android.content.Context

/** Preserves the existing Brave ciphertext and AndroidKeyStore alias. */
class SearchSecret(context: Context) : EncryptedSecret(context, "brave", "nodellm-search-secret")
