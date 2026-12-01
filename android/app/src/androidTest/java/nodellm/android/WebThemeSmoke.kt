package nodellm.android

import com.google.gson.JsonParser

/** Checks rendered colors and font loading, including the actual dark button cascade. */
object WebThemeSmoke {
    fun check(evaluate: (String) -> String, waitFor: (String) -> Unit,
              capture: (String) -> Map<String, Any>): Map<String, Any> {
        val previous = evaluate("document.documentElement.dataset.theme || null")
        val themes = linkedMapOf<String, Any>()
        try {
            for (theme in listOf("light", "dark")) {
                evaluate("document.documentElement.dataset.theme = '$theme'")
                waitFor("document.fonts.status === 'loaded'")
                val result = JsonParser.parseString(evaluate("""(() => {
                    const root = getComputedStyle(document.documentElement);
                    const token = name => root.getPropertyValue('--' + name).trim();
                    function luminance(color) {
                        const values = color.startsWith('#')
                            ? color.slice(1).match(/../g).map(v => parseInt(v, 16))
                            : color.match(/[\d.]+/g).slice(0, 3).map(Number);
                        const c = values.map(v => { v /= 255; return v <= .04045 ? v / 12.92 : ((v + .055) / 1.055) ** 2.4; });
                        return c[0] * .2126 + c[1] * .7152 + c[2] * .0722;
                    }
                    function ratio(a, b) {
                        const x = luminance(a), y = luminance(b);
                        return (Math.max(x, y) + .05) / (Math.min(x, y) + .05);
                    }
                    const button = getComputedStyle(document.querySelector('.primary'));
                    const ratios = {
                        body: ratio(token('text'), token('bg')),
                        muted: ratio(token('muted'), token('bg')),
                        mutedPanel: ratio(token('muted'), token('panel')),
                        privacy: ratio(token('muted'), token('accent-soft')),
                        button: ratio(button.color, button.backgroundColor),
                        navigation: ratio(token('accent'), token('accent-soft')),
                        copper: ratio(token('copper'), token('copper-soft')),
                        lime: ratio(token('lime'), token('lime-soft')),
                        error: ratio(token('error'), token('panel'))
                    };
                    return { background: token('bg'), accent: token('accent'), ratios,
                        fontLoaded: [...document.fonts].some(f => f.family === 'Node Display' && f.status === 'loaded'),
                        horizontalOverflow: document.documentElement.scrollWidth > innerWidth };
                })()""")) .asJsonObject
                check(result["fontLoaded"].asBoolean) { "Bundled display font did not load" }
                check(!result["horizontalOverflow"].asBoolean) { "$theme theme overflows the viewport" }
                result.getAsJsonObject("ratios").entrySet().forEach { (name, value) ->
                    check(value.asDouble >= 4.5) { "$theme $name contrast below 4.5: ${value.asDouble}" }
                }
                // Capture only after two frames have painted the new theme.
                evaluate("window.themePainted=false;requestAnimationFrame(()=>requestAnimationFrame(()=>window.themePainted=true))")
                waitFor("window.themePainted === true")
                themes[theme] = mapOf("colors" to result.toString(), "visibleUi" to capture("ui-$theme"))
            }
        } finally {
            evaluate("if ($previous === null) delete document.documentElement.dataset.theme; else document.documentElement.dataset.theme=$previous")
        }
        return themes
    }
}
