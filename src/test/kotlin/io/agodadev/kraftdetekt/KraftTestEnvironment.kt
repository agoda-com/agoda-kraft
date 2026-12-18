package io.agodadev.kraftdetekt

import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.config.addJvmClasspathRoots
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.JVMConfigurationKeys
import java.io.File

/**
 * A Kotlin compiler environment for type-resolved rule tests that always includes the running JDK.
 *
 * Detekt's `@KotlinCoreEnvironmentTest` environment does not add the JDK, so JDK types such as
 * `java.time.Instant` or `java.math.BigDecimal` stay unresolved and rules that depend on them silently
 * report nothing. Rules in this module are tested against this environment instead.
 */
object KraftTestEnvironment {
    val environment: KotlinCoreEnvironment by lazy {
        val disposable = Disposer.newDisposable("kraft-test-environment")
        Runtime.getRuntime().addShutdownHook(Thread { Disposer.dispose(disposable) })
        val configuration = CompilerConfiguration().apply {
            put(CommonConfigurationKeys.MODULE_NAME, "kraft_test")
            put(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.NONE)
            put(JVMConfigurationKeys.JDK_HOME, File(System.getProperty("java.home")))
            addJvmClasspathRoots(
                System.getProperty("java.class.path")
                    .split(File.pathSeparator)
                    .filter { it.isNotBlank() }
                    .map(::File)
                    .filter { it.exists() },
            )
        }
        KotlinCoreEnvironment.createForProduction(disposable, configuration, EnvironmentConfigFiles.JVM_CONFIG_FILES)
    }
}
