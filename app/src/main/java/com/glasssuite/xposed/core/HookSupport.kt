package com.glasssuite.xposed.core

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable

/**
 * Crash-isolated helpers over `libxposed` API 102 (`XposedModule.hook`).
 * Every hook registration and every callback runs inside [runCatching] with
 * [ExceptionMode.PROTECTIVE] so host processes are never crashed by hook faults.
 */
internal object HookSupport {

    fun hookBefore(
        module: XposedModule,
        executable: Executable,
        id: String? = null,
        block: (XposedInterface.Chain) -> Unit,
    ): XposedInterface.HookHandle? = runCatching {
        val builder = module.hook(executable).setExceptionMode(ExceptionMode.PROTECTIVE)
        if (id != null) builder.setId(id)
        builder.intercept { chain ->
            runCatching { block(chain) }.onFailure { t ->
                GlassLog.w("before-hook failed on ${executable.name}", t)
            }
            chain.proceed()
        }
    }.onFailure { t ->
        GlassLog.w("failed to register before-hook on ${executable.name}", t)
    }.getOrNull()

    fun hookAfter(
        module: XposedModule,
        executable: Executable,
        id: String? = null,
        block: (XposedInterface.Chain, Any?) -> Unit,
    ): XposedInterface.HookHandle? = runCatching {
        val builder = module.hook(executable).setExceptionMode(ExceptionMode.PROTECTIVE)
        if (id != null) builder.setId(id)
        builder.intercept { chain ->
            val result = chain.proceed()
            runCatching { block(chain, result) }.onFailure { t ->
                GlassLog.w("after-hook failed on ${executable.name}", t)
            }
            result
        }
    }.onFailure { t ->
        GlassLog.w("failed to register after-hook on ${executable.name}", t)
    }.getOrNull()

    fun hookIntercept(
        module: XposedModule,
        executable: Executable,
        id: String? = null,
        block: (XposedInterface.Chain) -> Any?,
    ): XposedInterface.HookHandle? = runCatching {
        val builder = module.hook(executable).setExceptionMode(ExceptionMode.PROTECTIVE)
        if (id != null) builder.setId(id)
        builder.intercept { chain ->
            try {
                block(chain)
            } catch (t: Throwable) {
                GlassLog.w("intercept-hook failed on ${executable.name}; proceeding unmodified", t)
                chain.proceed()
            }
        }
    }.onFailure { t ->
        GlassLog.w("failed to register intercept-hook on ${executable.name}", t)
    }.getOrNull()
}
