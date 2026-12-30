package com.neo.browser.engine

/**
 * Existing Gecko plugins do not expose the runtime's preferred color scheme in
 * engine-api. Use their live runtime, never GeckoRuntime.getDefault(), which
 * can create a separate runtime. This preference applies to ALL sessions.
 */
internal fun GeckoEngineRuntime.setLightPagePreference(light: Boolean) {
    try {
        val field = javaClass.getDeclaredField("runtime").apply { isAccessible = true }
        val runtime = field.get(this) ?: return
        val settings = runtime.javaClass.getMethod("getSettings").invoke(runtime) ?: return
        val type = settings.javaClass
        val name = if (light) "COLOR_SCHEME_LIGHT" else "COLOR_SCHEME_SYSTEM"
        val target = type.getField(name).getInt(null)
        if (type.getMethod("getPreferredColorScheme").invoke(settings) != target) {
            type.getMethod("setPreferredColorScheme", Integer.TYPE).invoke(settings, target)
        }
    } catch (_: ReflectiveOperationException) {
        // On older/incompatible engines Dark Reader still handles the document itself.
    }
}
