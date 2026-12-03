// Offline replay of drafters over recorded greedy streams (no model): accepted tokens per pass and modelled speed-up.
//   draft-sim tok_dir mode [k]     modes: ngram | suffix | suffix-hist | suffix-adapt | suffix-hist-adapt
// tok_dir/NAME.tok = ids of prompt+greedy output (draft-bench gen / tokenize), optional NAME.mask (1 = generated token,
// only those are drafted). History = hist-NAME.tok when present, else for chats every earlier stream in name order.
#include "suffix-index.hpp"
#include "ngram-draft.hpp"
#include "draft-policy.hpp"
#include "draft-bench-util.hpp"
#include <cstdio>
#include <map>

using namespace draft_bench;

namespace {
struct Stream { Tokens ids; std::vector<char> mask; size_t prompt = 0; };

Stream load(const std::string &dir, const std::string &name) {
    Stream s;
    read_tokens(dir + "/" + name + ".tok", s.prompt, s.ids);
    s.mask.assign(s.ids.size(), 0);
    std::ifstream m(dir + "/" + name + ".mask");
    if (m) { std::string line; std::getline(m, line); for (size_t i = 0; i < line.size() && i < s.mask.size(); ++i) s.mask[i] = line[i] == '1'; }
    else for (size_t i = s.prompt; i < s.ids.size(); ++i) s.mask[i] = 1;
    return s;
}

constexpr double tree_state_copy = 0.15;  // two recurrent-state copies, in plain-step units (19 MiB each)
struct Totals { long tree_extra = 0; long tokens = 0; double cost = 0; long passes = 0, drafted = 0, accepted = 0; long hist[10] = {0}; };
struct Bucket { long n = 0, ok = 0; };
std::map<int, Bucket> calibration;

Totals replay(const Stream &s, const std::vector<const Stream *> &history, const std::string &mode, int k) {
    SuffixIndex index;
    BatchCostModel model;
    const bool suffix = mode.rfind("suffix", 0) == 0, use_history = mode.find("hist") != std::string::npos, adapt = mode.find("adapt") != std::string::npos;
    if (suffix && use_history) for (auto *h : history) { index.append(h->ids); index.separator(); }
    Totals t;
    size_t pos = 0;
    while (pos < s.ids.size()) {
        if (!s.mask[pos]) { if (suffix) index.append(s.ids[pos]); ++pos; continue; }
        if (suffix) index.append(s.ids[pos]);  // `first`, sampled and about to be decoded
        Tokens draft;
        std::vector<float> conf;
        if (suffix) { auto d = index.draft(k); draft = d.tokens; conf = d.confidence;
            if (adapt) { int L = best_draft_length(conf, model); draft.resize(static_cast<size_t>(L)); conf.resize(static_cast<size_t>(L)); } }
        else { Tokens h(s.ids.begin(), s.ids.begin() + static_cast<long>(pos) + 1); NgramDraftConfig c; c.max_draft = k; draft = ngram_draft(h, c); }
        size_t kept = 0, alt_kept = 0;
        Tokens draft_alt;
        double extra_rows = 0;
        if (mode.find("tree") != std::string::npos && !draft.empty()) {  // second branch: other first token, same length
            auto alt = index.draft(static_cast<int>(draft.size()), draft[0]);
            size_t k2 = 0;
            while (k2 < alt.tokens.size() && pos + 1 + k2 < s.ids.size() && s.mask[pos + 1 + k2] && s.ids[pos + 1 + k2] == alt.tokens[k2]) ++k2;
            if (!alt.tokens.empty()) { extra_rows = static_cast<double>(draft.size()) + 1; t.tree_extra += k2; draft_alt = alt.tokens; alt_kept = k2; }
        }
        while (kept < draft.size() && pos + 1 + kept < s.ids.size() && s.mask[pos + 1 + kept] && s.ids[pos + 1 + kept] == draft[kept]) ++kept;
        for (size_t i = 0; i < conf.size() && i <= kept; ++i) { auto &b = calibration[static_cast<int>(conf[i] * 10)]; ++b.n; b.ok += i < kept; }
        if (extra_rows > 0 && alt_kept > kept) { kept = alt_kept; draft = draft_alt; }
        t.cost += draft.empty() ? 1.0 : model.cost(static_cast<int>(draft.size()) + 1 + static_cast<int>(extra_rows)) + (extra_rows > 0 ? tree_state_copy : 0);
        ++t.passes; t.tokens += 1 + static_cast<long>(kept); t.drafted += static_cast<long>(draft.size()); t.accepted += static_cast<long>(kept);
        ++t.hist[std::min<size_t>(kept, 9)];
        if (suffix) for (size_t i = 0; i < kept; ++i) index.append(s.ids[pos + 1 + i]);
        pos += 1 + kept;
    }
    return t;
}
}  // namespace

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    const std::string dir = argv[1], mode = argv[2];
    const int k = argc > 3 ? std::atoi(argv[3]) : 8;
    std::vector<std::string> names;
    for (auto &n : prompt_names(dir)) names.push_back(n);
    std::string list;
    if (DIR *d = opendir(dir.c_str())) { while (auto *e = readdir(d)) { std::string f = e->d_name; if (f.size() > 4 && f.substr(f.size() - 4) == ".tok") list += f.substr(0, f.size() - 4) + "\n"; } closedir(d); }
    names.clear();
    std::stringstream ss(list); std::string n; while (ss >> n) names.push_back(n);
    std::sort(names.begin(), names.end());
    std::vector<Stream> all; for (auto &name : names) all.push_back(load(dir, name));
    Totals sum;
    for (size_t i = 0; i < names.size(); ++i) {
        if (names[i].rfind("hist-", 0) == 0) continue;
        std::vector<const Stream *> history;
        for (size_t j = 0; j < names.size(); ++j) {
            const bool chat = names[i].size() > 0 && isdigit(names[i][0]);
            if (names[j] == "hist-" + names[i] || (chat && j < i)) history.push_back(&all[j]);
        }
        const Totals t = replay(all[i], history, mode, k);
        std::printf("%-10s %-18s tok/pass %.2f  model speedup x%.2f  drafted %ld accepted %ld  hist0..9:", names[i].c_str(), mode.c_str(),
                    double(t.tokens) / t.passes, t.tokens / t.cost, t.drafted, t.accepted);
        for (int h = 0; h < 10; ++h) std::printf(" %ld", t.hist[h]);
        std::printf("\n");
        sum.tokens += t.tokens; sum.cost += t.cost; sum.passes += t.passes;
    }
    std::printf("TOTAL %s k=%d: tok/pass %.3f model speedup x%.3f\n", mode.c_str(), k, double(sum.tokens) / sum.passes, sum.tokens / sum.cost);
    if (getenv("CALIB")) for (auto &[b, v] : calibration) std::printf("calib conf %.1f-%.1f: n=%ld accepted=%.2f\n", b / 10.0, b / 10.0 + 0.1, v.n, double(v.ok) / v.n);
    return 0;
}
