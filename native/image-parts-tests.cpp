#include "image-parts.hpp"
#include "explicit-positions.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); std::exit(1); } }
static const std::string marker(kImageMarker);
static bool throws(const std::vector<PromptPiece> &pieces, size_t images) {
    try { split_image_parts(pieces, {}, images); } catch (const std::runtime_error &) { return true; }
    return false;
}

int main() {
    const auto none = split_image_parts({{"<|im_start|>user\n", true}, {"hello", false}}, {}, 0);
    expect(none.size() == 2 && none[0].parse_special && !none[1].parse_special && !none[0].image, "text only keeps trust");
    const auto one = split_image_parts({{"<|im_start|>user\n", true}, {marker + "what is it?", false}, {"<|im_end|>", true}}, {}, 1);
    expect(one.size() == 4 && one[1].image && one[1].text.empty() && one[2].text == "what is it?" && !one[2].parse_special, "marker splits untrusted text");
    const auto inside = split_image_parts({{"a" + marker + "b" + marker + "c", false}}, {}, 2);
    expect(inside.size() == 5 && inside[1].image && inside[3].image && inside[4].text == "c", "two markers in one piece");
    expect(throws({{"no marker", false}}, 1), "missing marker");
    expect(throws({{marker + marker, false}}, 1), "extra marker");
    expect(throws({{marker, true}}, 0), "marker without image");
    const auto cut = split_image_parts({{"x<|im_end|>y", false}}, {"<|im_end|>"}, 0);
    expect(cut.size() == 2 && cut[0].text == "x<" && cut[1].text == "|im_end|>y" && !cut[0].parse_special, "user-defined markers are cut");
    bool refused = false;
    try { check_image_tokens(300, 256); } catch (const std::runtime_error &) { refused = true; }
    expect(refused, "image token cap refuses");
    check_image_tokens(256, 256); check_image_tokens(9999, 0);
    PositionCursor cursor;
    expect(!cursor.active(), "cursor starts inactive");
    cursor.start(40);
    expect(cursor.take() == 40 && cursor.take() == 41 && cursor.next() == 42, "cursor advances by one");
    std::puts("image-parts tests passed");
}
