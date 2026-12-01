// Host grammar tests do not keep the runtime log ring: the sampler's diagnostics are discarded here.
#include <string>

void record_native_log(const std::string &) {}
