# Minimal interpreter from the pinned upstream source; no HTTP/client/subprocess helpers.
set(NODE_TEMPLATE_SOURCES
    ${LLAMA_SOURCE_DIR}/common/jinja/lexer.cpp
    ${LLAMA_SOURCE_DIR}/common/jinja/parser.cpp
    ${LLAMA_SOURCE_DIR}/common/jinja/runtime.cpp
    ${LLAMA_SOURCE_DIR}/common/jinja/string.cpp
    ${LLAMA_SOURCE_DIR}/common/jinja/value.cpp
    ${LLAMA_SOURCE_DIR}/common/unicode.cpp
    ${LLAMA_SOURCE_DIR}/common/json.cpp)
