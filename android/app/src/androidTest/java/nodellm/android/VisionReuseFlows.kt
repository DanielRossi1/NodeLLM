package nodellm.android

/** One message of a scripted conversation; [images] are fixture names, [tool] marks a tool result (call id = name). */
internal data class Msg(val role: String, val text: String, val images: List<String> = emptyList(), val tool: String? = null)

/** A scripted conversation: each step builds its messages from the answers already given (the baseline answers, so every configuration sees the same input). */
internal class ReuseFlow(val name: String, val steps: List<(List<String>) -> List<Msg>>)

internal object VisionReuseFlows {
    private const val DESCRIBE = "Describe this image in one or two sentences."
    private const val COUNT = "How many circles and how many squares are in the image? Answer briefly."
    private val LONG = (1..60).joinToString(" ") { "Entry $it: the archive lists a drawing of a house with a roof, a door and a sun." }
    private fun user(text: String, vararg images: String) = Msg("user", text, images.toList())
    private fun assistant(text: String) = Msg("assistant", text)
    private fun tool(text: String) = Msg("tool", text, tool = "lookup")

    val all = listOf(
        // A tool loop: the same image is part of every step's prompt, and the model's own turn grows the history.
        ReuseFlow("toolDescribe", listOf(
            { _ -> listOf(user(DESCRIBE, "scene.png")) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool("Note found: this picture was drawn in 2026.")) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool("Note found: this picture was drawn in 2026."), assistant(a[1]), user("Say it in five words.")) })),
        ReuseFlow("followUpCount", listOf(
            { _ -> listOf(user(COUNT, "shapes.png")) },
            { a -> listOf(user(COUNT, "shapes.png"), assistant(a[0]), user("What colors are the circles?")) },
            { a -> listOf(user(COUNT, "shapes.png"), assistant(a[0]), user("What colors are the circles?"), assistant(a[1]), user("Which shape is leftmost?")) })),
        ReuseFlow("toolOcr", listOf(
            { _ -> listOf(user("Read the text in the image exactly.", "text.png")) },
            { a -> listOf(user("Read the text in the image exactly.", "text.png"), assistant(a[0]), tool("The text is a logo."), ) })),
        ReuseFlow("toolShapes", listOf(
            { _ -> listOf(user(COUNT, "shapes.png")) },
            { a -> listOf(user(COUNT, "shapes.png"), assistant(a[0]), tool("Counting service: 4 circles, 2 squares.")) },
            { a -> listOf(user(COUNT, "shapes.png"), assistant(a[0]), tool("Counting service: 4 circles, 2 squares."), assistant(a[1]), tool("Second source agrees."), ) })),
        // A tool result longer than one decode batch: the chunk after the image is split into several batches.
        ReuseFlow("toolLongResult", listOf(
            { _ -> listOf(user(DESCRIBE, "scene.png")) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool(LONG)) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool(LONG), assistant(a[1]), user("Thanks. Say done.")) })),
        // The same loop continued by another tool call: the previous prompt's text after the image is a long identical prefix (whole decode blocks are reused).
        ReuseFlow("toolLongChain", listOf(
            { _ -> listOf(user(DESCRIBE, "scene.png")) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool(LONG)) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool(LONG), assistant(a[1]), tool("Second source agrees.")) },
            { a -> listOf(user(DESCRIBE, "scene.png"), assistant(a[0]), tool(LONG), assistant(a[1]), tool("Second source agrees."), assistant(a[2]), tool("Third source agrees.")) })),
        ReuseFlow("twoImages", listOf(
            { _ -> listOf(user("Image 1 is first and image 2 is second. Name the shape and color in each.", "pair-1.png", "pair-2.png")) },
            { a -> listOf(user("Image 1 is first and image 2 is second. Name the shape and color in each.", "pair-1.png", "pair-2.png"), assistant(a[0]), user("Which one is bigger?")) })),
        // The image changes, then comes back: the first prefix differs at the image, the third finds the embeddings again.
        ReuseFlow("imageSwitch", listOf(
            { _ -> listOf(user(DESCRIBE, "scene.png")) },
            { _ -> listOf(user(DESCRIBE, "shapes.png")) },
            { _ -> listOf(user(DESCRIBE, "scene.png")) })),
        // A text turn and an image turn of the same owner share the system prompt but never an image cell.
        ReuseFlow("textThenImage", listOf(
            { _ -> listOf(user("Say hello in one short sentence.")) },
            { a -> listOf(user("Say hello in one short sentence."), assistant(a[0]), user(DESCRIBE, "scene.png")) },
            { _ -> listOf(user("What is 17 times 3? Reply with the number only.")) },
            { _ -> listOf(user(DESCRIBE, "scene.png")) })))
}
