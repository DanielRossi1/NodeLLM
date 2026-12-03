#pragma once
// Choice of the draft length from the measured cost of a verification batch. Decode is memory-bound: a batch of a few
// rows costs about one row, larger batches grow. The expected speed-up of drafting L tokens with confidences p_i is
// (1 + sum_j prod_{i<=j} p_i) / cost(L + 1), with cost(1) = 1 the plain step; the best L (0 = do not draft) is taken.
#include <algorithm>
#include <cstdlib>
#include <string>
#include <utility>
#include <vector>

class BatchCostModel {
public:
    static constexpr int kMaxRows = 33;
    // Default: lossless (row-invariant) verification on the SM-A528B, Qwen3.5-2B Q4_K_M, median ms over the 87.5 ms
    // single row (build/x10/invariance/REPORT.md): N=2 ~120, N=4 ~161, N=8 ~287, N=32 ~1020; N=5..7 and N=16 interpolated.
    // Any device or kernel change replaces it: parse() takes "rows:ratio,rows:ratio,..." (cost relative to one row).
    BatchCostModel() : BatchCostModel(default_points()) {}
    explicit BatchCostModel(const std::vector<std::pair<int, float>> &points) {
        for (int r = 1; r < kMaxRows; ++r) cost_[r] = interpolate(points, r);
    }
    static std::vector<std::pair<int, float>> default_points() {
        return {{1, 1.0f}, {2, 1.37f}, {4, 1.84f}, {5, 2.5f}, {8, 3.28f}, {16, 6.0f}, {32, 11.7f}};
    }
    // Empty or malformed text yields the default.
    static std::vector<std::pair<int, float>> parse(const char *text) {
        std::vector<std::pair<int, float>> points;
        std::string rest = text ? text : "";
        size_t at = 0;
        while (at < rest.size()) {
            const size_t comma = std::min(rest.find(',', at), rest.size()), colon = rest.find(':', at);
            if (colon == std::string::npos || colon > comma) return default_points();
            const int rows = std::atoi(rest.substr(at, colon - at).c_str());
            const float ratio = static_cast<float>(std::atof(rest.substr(colon + 1, comma - colon - 1).c_str()));
            if (rows < 1 || ratio <= 0 || (!points.empty() && rows <= points.back().first)) return default_points();
            points.emplace_back(rows, ratio);
            at = comma + 1;
        }
        return points.empty() ? default_points() : points;
    }
    float cost(int rows) const { return cost_[std::clamp(rows, 1, kMaxRows - 1)]; }
    // Verification of `rows` rows took `ms`, `single_ms` is the plain step: smoothed ratio per row count.
    void observe(int rows, double ms, double single_ms) {
        if (rows < 2 || rows >= kMaxRows || single_ms <= 0) return;
        const float ratio = static_cast<float>(ms / single_ms);
        cost_[rows] = 0.8f * cost_[rows] + 0.2f * std::max(ratio, cost_[rows - 1]);
    }
private:
    static float interpolate(const std::vector<std::pair<int, float>> &points, int rows) {
        if (rows <= points.front().first) return points.front().second;
        for (size_t i = 1; i < points.size(); ++i)
            if (rows <= points[i].first) {
                const float t = static_cast<float>(rows - points[i - 1].first) / static_cast<float>(points[i].first - points[i - 1].first);
                return points[i - 1].second + t * (points[i].second - points[i - 1].second);
            }
        const auto &last = points.back();  // beyond the last point: extend with the slope of the last segment
        const auto &before = points.size() > 1 ? points[points.size() - 2] : last;
        const float slope = last.first > before.first ? (last.second - before.second) / static_cast<float>(last.first - before.first) : 0.0f;
        return last.second + slope * static_cast<float>(rows - last.first);
    }
    float cost_[kMaxRows];
};

// `confidence` per drafted token, `extra` = per-token cost of producing the draft (in plain steps; 0 for lookup drafts).
inline int best_draft_length(const std::vector<float> &confidence, const BatchCostModel &model, float extra = 0.0f) {
    float expected = 1.0f, chain = 1.0f, best = 1.03f;  // 3% margin: rollback and bookkeeping are not free
    int length = 0;
    for (size_t i = 0; i < confidence.size(); ++i) {
        chain *= std::clamp(confidence[i], 0.0f, 1.0f);
        expected += chain;
        const float speed = expected / (model.cost(static_cast<int>(i) + 2) + extra * static_cast<float>(i + 1));
        if (speed > best) { best = speed; length = static_cast<int>(i) + 1; }
    }
    return length;
}
