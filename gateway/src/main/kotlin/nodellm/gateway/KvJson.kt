package nodellm.gateway

import nodellm.core.KvCacheMode

/** Optional V cache mode of a request: absent or JSON null means "same as K" (null), so older clients keep symmetric caches. */
internal fun JsonFields.optionalValueCache(name: String = "kvValueCache"): KvCacheMode? =
    if (!has(name) || data.get(name).isJsonNull) null else KvCacheMode.valueOf(string(name, 16))
