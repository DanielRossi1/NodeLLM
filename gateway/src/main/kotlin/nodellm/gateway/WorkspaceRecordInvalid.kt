package nodellm.gateway

/** Only stored JSON/schema boundaries produce this error; operational and unexpected failures propagate. */
internal class WorkspaceRecordInvalid(message: String = "Saved workspace metadata is invalid", cause: Throwable? = null) :
    IllegalStateException(message, cause) {
    companion object {
        fun <T> checked(validate: () -> T): T = try { validate() }
        catch (error: WorkspaceRecordInvalid) { throw error }
        catch (error: com.google.gson.JsonSyntaxException) { throw WorkspaceRecordInvalid(cause = error) }
        catch (error: IllegalArgumentException) { throw WorkspaceRecordInvalid(cause = error) }
        catch (error: IllegalStateException) { throw WorkspaceRecordInvalid(cause = error) }
        catch (error: ArithmeticException) { throw WorkspaceRecordInvalid(cause = error) }
    }
}

/** A shared index is not an individual damaged entry and must never be hidden by a per-entry listing. */
internal class WorkspaceIndexInvalid(cause: WorkspaceRecordInvalid) :
    IllegalStateException("Shared workspace metadata is invalid. Existing data was not changed.", cause) {
    companion object {
        fun <T> read(load: () -> T): T = try { load() }
        catch (error: WorkspaceRecordInvalid) { throw WorkspaceIndexInvalid(error) }
    }
}
