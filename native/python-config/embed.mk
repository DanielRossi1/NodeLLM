CFLAGS += -I$(NODE_PYTHON_CONFIG)
# extmod sources live outside the default embed package; their qstrs must be collected here.
EXTMOD_SOURCES := $(shell cat $(NODE_PYTHON_CONFIG)/extmod-modules.txt)
SRC_QSTR += $(addprefix $(MICROPYTHON_TOP)/extmod/,$(EXTMOD_SOURCES))
include $(MICROPYTHON_TOP)/ports/embed/embed.mk
