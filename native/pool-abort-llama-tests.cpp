// Aborting a graph on a persistent ggml threadpool must leave no worker inside that graph (host, needs the patched ggml-cpu).
// The graph mimics a hybrid model: chains of tiny "solo" nodes (computed by thread 0 only, no barrier between them) followed by
// a matmul that every worker takes part in. Aborting inside a chain used to make thread 0 stop at a node the workers had already
// passed, so ggml_graph_compute returned while they still ran the old graph. Iterations: argv[1] (default 1000).
#include "ggml.h"
#include "ggml-cpu.h"
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <thread>
#include <vector>

namespace {
constexpr int kWidth = 256, kChain = 5, kSegments = 4, kThreads = 4;
struct Cutoff { std::atomic<int> calls{0}; int stop_at = -1; };
bool abort_at(void *data) { auto *c = static_cast<Cutoff *>(data); return c->stop_at >= 0 && ++c->calls >= c->stop_at; }

struct Net {
    std::vector<uint8_t> memory;
    ggml_context *ctx; ggml_tensor *input, *output; ggml_cgraph *graph;
    Net() : memory(8u << 20) {
        ggml_init_params params{memory.size(), memory.data(), false};
        ctx = ggml_init(params);
        input = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, kWidth);
        ggml_tensor *one = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, kWidth), *weights = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, kWidth, kWidth);
        ggml_set_f32(one, 1.0f);
        for (int i = 0; i < kWidth * kWidth; ++i) ggml_set_f32_1d(weights, i, i / kWidth == i % kWidth ? 1.0f : 0.0f); // identity
        ggml_tensor *x = input;
        for (int s = 0; s < kSegments; ++s) {
            for (int c = 0; c < kChain; ++c) x = ggml_add(ctx, x, one);
            x = ggml_mul_mat(ctx, weights, x);
        }
        output = x; graph = ggml_new_graph(ctx); ggml_build_forward_expand(graph, output);
    }
    ~Net() { ggml_free(ctx); }
    // Returns the compute status; true result check only for a complete run.
    ggml_status run(ggml_threadpool *pool, Cutoff &cutoff, float start) {
        for (int i = 0; i < kWidth; ++i) ggml_set_f32_1d(input, i, start);
        ggml_cplan plan = ggml_graph_plan(graph, kThreads, pool);
        std::vector<uint8_t> work(plan.work_size);
        plan.work_data = work.data(); plan.abort_callback = abort_at; plan.abort_callback_data = &cutoff;
        return ggml_graph_compute(graph, &plan);
    }
};
}  // namespace

int main(int argc, char **argv) {
    const int iterations = argc > 1 ? std::atoi(argv[1]) : 1000;
    std::atomic<bool> finished{false};
    std::thread watchdog([&] {
        for (int i = 0; i < 300 && !finished; ++i) std::this_thread::sleep_for(std::chrono::milliseconds(100));
        if (!finished) { std::fprintf(stderr, "FAIL pool-abort: hang (a worker stayed in an aborted graph)\n"); std::_Exit(1); }
    });
    Net net;
    int failures = 0, aborted = 0;
    for (const uint32_t poll : {0u, 50u}) {
        ggml_threadpool_params params = ggml_threadpool_params_default(kThreads);
        params.poll = poll;
        ggml_threadpool *pool = ggml_threadpool_new(&params);
        for (int it = 0; it < iterations; ++it) {
            Cutoff cutoff; cutoff.stop_at = 1 + it % (kSegments * (kChain + 1) + 2);  // sweeps every node, then one past the end
            if (net.run(pool, cutoff, 0.0f) == GGML_STATUS_ABORTED) ++aborted;
            if (it % 2) ggml_threadpool_pause(pool);  // like RequestRuntime::park
            Cutoff clean;  // the next request on the same pool: complete and exact (each segment adds kChain)
            const float start = static_cast<float>(it % 7);
            if (net.run(pool, clean, start) != GGML_STATUS_SUCCESS || ggml_get_f32_1d(net.output, kWidth - 1) != start + kChain * kSegments) {
                std::fprintf(stderr, "FAIL pool-abort: iteration %d poll %u cutoff %d got %g\n", it, poll, cutoff.stop_at, ggml_get_f32_1d(net.output, kWidth - 1));
                ++failures;
            }
        }
        ggml_threadpool_free(pool);
    }
    finished = true; watchdog.join();
    std::printf("pool-abort: %d iterations x2 pools, %d aborted, %d failures\n", iterations, aborted, failures);
    return failures ? 1 : 0;
}
