// Host checks for the reasoning budget detector (no model needed; closing tokens are verified on the target).
#include "reasoning-budget.hpp"
#include <cstdio>
#include <cstdlib>
#include <cstring>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "Reasoning budget check failed: %s\n", message); std::exit(1); }
}
static int feed(ReasoningBudget &budget, const char *const *pieces, int count) {
    for (int index = 0; index < count; ++index)
        if (budget.observe(pieces[index], std::strlen(pieces[index]))) return index;
    return -1;
}

int main() {
    // Regression: MiniCPM5 reasoned for 4096 tokens without answering; the budget fires inside <think>.
    const char *open[] = {"<think>", "\n", "We", " need", " to", " think", " more", " and", " more"};
    ReasoningBudget opened("<|im_start|>assistant\n", 5);
    expect(feed(opened, open, 9) == 4, "fires on the fifth reasoning piece");

    // Split markers across pieces are recognised.
    const char *split[] = {"<th", "ink>", "a", "b", "c", "d", "e", "f"};
    ReasoningBudget pieces("", 4);
    expect(feed(pieces, split, 8) == 4, "opening tag split across pieces: counted from the piece that completes it");

    // A block the model closes itself never triggers, even after the budget.
    const char *closed[] = {"<think>", "short", "</th", "ink>", "answer", "answer", "answer", "answer", "answer"};
    ReasoningBudget finished("", 4);
    expect(feed(finished, closed, 9) == -1, "closed reasoning is left alone");

    // Prompts that prefill the opening tag start inside reasoning.
    const char *prefilled_text[] = {"step", "step", "step"};
    ReasoningBudget prefilled("<|im_start|>assistant\n<think>\n", 3);
    expect(feed(prefilled, prefilled_text, 3) == 2, "prefilled <think> counts from the first token");

    // No reasoning block, or no budget: never fires.
    const char *plain[] = {"Hello", " <think>", " is", " text", " here"};
    ReasoningBudget answer("", 1);
    expect(feed(answer, plain, 5) == -1, "a tag that is not at the start is plain text");
    ReasoningBudget unlimited("", 0);
    expect(feed(unlimited, open, 9) == -1, "budget 0 means no limit");

    // After closing, the detector stays silent for the answer.
    ReasoningBudget once("", 2);
    expect(feed(once, open, 9) == 1, "first trigger"); once.close();
    expect(feed(once, open, 9) == -1, "no second trigger after close");

    // Draft cap: the token that spends the budget is the last one of a speculative batch.
    ReasoningBudget capped("<|im_start|>assistant\n<think>\n", 5);
    expect(capped.left() == 5, "full budget left at the start");
    capped.observe("a", 1); capped.observe("b", 1);
    expect(capped.left() == 3, "three reasoning tokens left");
    for (int index = 0; index < 5; ++index) capped.observe("c", 1);
    expect(capped.left() == 1, "never below one while the block is open");
    capped.close(); expect(capped.left() == INT_MAX, "closed block: unbounded");
    expect(ReasoningBudget("", 0).left() == INT_MAX && ReasoningBudget("<think>", 0).left() == INT_MAX, "no budget: unbounded");

    // BUG-016: the budget lands inside a character split into byte-fallback tokens; closing waits for its last byte.
    ReasoningBudget utf8("", 3);
    expect(!utf8.observe("<think>", 7) && !utf8.observe("a", 1), "budget not yet spent");
    expect(utf8.observe("\xE2", 1) && utf8.defer(), "spent on the lead byte of U+2019: closing deferred");
    expect(utf8.observe("\x80", 1) && utf8.defer(), "still inside the character: deferred again");
    expect(utf8.observe("\x99", 1) && !utf8.defer(), "character complete: close now");
    ReasoningBudget whole("", 2);
    expect(!whole.observe("<think>", 7) && whole.observe("\xC3\xA8", 2) && !whole.defer(), "complete multi-byte piece: no delay");
    ReasoningBudget broken("", 2);
    expect(!broken.observe("<think>", 7), "opened");
    for (int index = 0; index < 3; ++index) expect(broken.observe("\xF0", 1) && broken.defer(), "invalid stream deferred at most three times");
    expect(broken.observe("\xF0", 1) && !broken.defer(), "bounded: closes after three deferrals");
    expect(!ReasoningBudget::incomplete_utf8("") && !ReasoningBudget::incomplete_utf8("ok") && !ReasoningBudget::incomplete_utf8("\xF0\x9F\x98\x80")
           && ReasoningBudget::incomplete_utf8("x\xF0\x9F\x98") && !ReasoningBudget::incomplete_utf8("\x80\x80\x80\x80"), "UTF-8 tail classification");
    // Regression: a closing that does not fit leaves the block open; the tracker must not be closed for it.
    ReasoningBudget skipped("", 2);
    expect(feed(skipped, open, 9) == 1 && skipped.inside(), "budget spent, closing not yet taken");
    expect(!ReasoningBudget::closing_fits(0, 10, 0), "an empty closing is never emitted");
    expect(!ReasoningBudget::closing_fits(6, 10, 3) && ReasoningBudget::closing_fits(5, 10, 3), "closing fits only before the output limit");
    expect(!ReasoningBudget::closing_fits(2147483646, 2147483647, 3), "no overflow near the int limit");
    std::puts("Reasoning budget checks passed: open/prefilled/split tags, self-closed blocks, plain text, unlimited, single close, UTF-8 boundary and skipped closing");
}
