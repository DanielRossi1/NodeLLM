package nodellm.gateway

/** Bounded-heap smoke for the maximum accepted extracted-text size; run with -Xmx64m on host. */
fun main() {
    val text = "canone contratto clausola pagamento ".repeat(228_572).take(8_000_000)
    check(text.length == 8_000_000)
    val excerpt = AttachmentContext.select(text, "canone pagamento", 6_000)
    check(excerpt.partial && excerpt.text.length <= 6_000)
    println("Attachment selection passed at ${text.length} characters with excerpt ${excerpt.text.length}")
}
