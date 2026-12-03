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

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import javax.script.ScriptEngine;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.ResourceLimits;
import org.graalvm.polyglot.io.IOAccess;

import com.norconex.commons.lang.map.Properties;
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

    /**
     * The methods of {@link Properties} a script may call: the ones that read
     * and write values. Not among them: the ones that hand out a file or a
     * class.
     */
    private static final Pattern PROPERTIES_METHODS = Pattern.compile(
            "get|set|add|setList|addList|put|remove|containsKey|isEmpty|size|clear|keySet"
                    + "|get(String|Integer|Long|Double|Float|BigDecimal|Boolean)s?");
    /** What may be done with the lists and sets those methods return. */
    private static final Set<String> COLLECTION_METHODS =
            Set.of("size", "isEmpty", "contains", "get", "indexOf");

    private SandboxedJavaScript() {
    }

    static ScriptEngine create(long maxStatements) {
        System.setProperty("polyglot.engine.WarnInterpreterOnly", "false");
        var builder = Context.newBuilder("js")
                .allowAllAccess(false)
                .allowHostAccess(hostAccess())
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

    /**
     * Of the objects a script is given (text, numbers, and the document fields
     * as {@link Properties}), it may use only what reads and writes values.
     * Everything else, such as a method that returns a file or a class, or
     * a class's own reflection methods, is out of reach.
     */
    private static HostAccess hostAccess() {
        var builder = HostAccess.newBuilder()
                .allowAccessInheritance(true)
                .allowListAccess(true)
                .allowIterableAccess(true)
                .allowIteratorAccess(true);
        for (var m : Properties.class.getMethods()) {
            if (m.getDeclaringClass() != Object.class
                    && PROPERTIES_METHODS.matcher(m.getName()).matches()
                    // not the one that converts a value to any class it is given
                    && !("get".equals(m.getName())
                            && m.getParameterCount() != 1)) {
                builder.allowAccess(m);
            }
        }
        for (var type : List.of(Collection.class, List.class)) {
            for (var m : type.getMethods()) {
                if (COLLECTION_METHODS.contains(m.getName())) {
                    builder.allowAccess(m);
                }
            }
        }
        return builder.build();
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
