package org.evomaster.core.output.compiler

import org.evomaster.core.output.OutputFormat
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/** Compile the actual writer output, not a manually reproduced version of it. */
internal object GeneratedRegressionCompiler {
    /**
     * Write source and compiled classes into the caller's temporary directory, then load the
     * generated class for [check]. The class loader is closed afterwards; the caller owns cleanup.
     */
    fun withClass(directory: Path, format: OutputFormat, name: String, code: String, check: (Class<*>) -> Unit) {
        Files.createDirectories(directory)
        val source = directory.resolve(name + if (format.isJava()) ".java" else ".kt")
        Files.writeString(source, code)
        CompilerForTestGenerated.compile(format, source.toFile(), directory.toFile())
        URLClassLoader(arrayOf(directory.toUri().toURL()), GeneratedRegressionCompiler::class.java.classLoader).use {
            check(it.loadClass(name))
        }
    }
}
