/* Copyright 2026 Norconex Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.norconex.importer.handler;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import javax.script.ScriptEngine;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.ResourceLimits;
import org.graalvm.polyglot.io.IOAccess;

import com.oracle.truffle.js.scriptengine.GraalJSScriptEngine;

/**
 * Creates JavaScript engines that run a script with nothing but the objects it
 * is given: no Java classes to look up, no files, no network, no processes,
 * no environment variables, no threads, and a cap on the statements one
 * evaluation can run (which stops endless loops).
 * <p>
 * A cap on memory is not offered by the GraalVM community edition, so a script
 * that builds very large strings or arrays can still use a lot of memory.
 * </p>
 */
final class SandboxedJavaScript {

    private SandboxedJavaScript() {
    }

    static ScriptEngine create(long maxStatements) {
        // Objects handed to the script (the document's fields and text) keep
        // their public methods, but the classes below, which are the doors
        // out of the sandbox, cannot be reached through them.
        var hostAccess = HostAccess.newBuilder(HostAccess.ALL)
                .denyAccess(Class.class)
                .denyAccess(ClassLoader.class, true)
                .denyAccess(Runtime.class)
                .denyAccess(System.class)
                .denyAccess(Thread.class, true)
                .denyAccess(Process.class, true)
                .denyAccess(ProcessBuilder.class)
                .denyAccess(Method.class)
                .denyAccess(Field.class)
                .denyAccess(Constructor.class)
                .denyAccess(Proxy.class, true)
                .denyAccess(java.lang.invoke.MethodHandle.class, true)
                .denyAccess(java.lang.invoke.MethodHandles.class, true)
                .build();
        System.setProperty("polyglot.engine.WarnInterpreterOnly", "false");
        var builder = Context.newBuilder("js")
                .allowAllAccess(false)
                .allowHostAccess(hostAccess)
                .allowHostClassLookup(name -> false)
                .allowHostClassLoading(false)
                .allowIO(IOAccess.NONE)
                .allowNativeAccess(false)
                .allowCreateThread(false)
                .allowCreateProcess(false)
                .allowEnvironmentAccess(EnvironmentAccess.NONE)
                .allowPolyglotAccess(PolyglotAccess.NONE)
                .allowExperimentalOptions(false);
        if (maxStatements > 0) {
            builder.resourceLimits(ResourceLimits.newBuilder()
                    .statementLimit(maxStatements, null)
                    .build());
        }
        return GraalJSScriptEngine.create(null, builder);
    }

    /** Gives each evaluation its full allowance of statements again. */
    static void resetLimits(ScriptEngine engine) {
        if (engine instanceof GraalJSScriptEngine js) {
            js.getPolyglotContext().resetLimits();
        }
    }

    /**
     * Whether the failure is the script running out of what it was allowed,
     * which leaves the engine unusable.
     */
    static boolean isOutOfResources(Throwable t) {
        for (var e = t; e != null; e = e.getCause()) {
            if (e instanceof PolyglotException pe
                    && (pe.isResourceExhausted() || pe.isCancelled())) {
                return true;
            }
        }
        return false;
    }
}
