/* Copyright 2024-2026 Norconex Inc.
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

import static com.norconex.importer.handler.ScriptRunner.JAVASCRIPT_ENGINE;
import static com.norconex.importer.handler.ScriptRunner.VELOCITY_ENGINE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.norconex.commons.lang.map.Properties;

@Timeout(30)
class ScriptRunnerTest {

    @Test
    void testWithScript() {
        var script1 = "#set($content = \"abc\")";
        var script2 = "#set($content = \"def\")";
        var runner1 = new ScriptRunner<>(VELOCITY_ENGINE, script1);
        var runner2 = runner1.withScript(script2);

        // check scripts are different but engine remained the same
        assertThat(runner1.getScript()).isEqualTo(script1);
        assertThat(runner2.getScript()).isEqualTo(script2);
        assertThat(runner1.getEngineName()).isEqualTo(VELOCITY_ENGINE);
        assertThat(runner2.getEngineName()).isEqualTo(VELOCITY_ENGINE);
    }

    @Test
    void testInvalidEngine() {
        assertThatExceptionOfType(IllegalArgumentException.class)
                .isThrownBy(() -> new ScriptRunner<>("badone", ""));
    }

    // Sandbox

    private static Object sandboxed(String script, long max)
            throws DocHandlerException {
        return new ScriptRunner<>(JAVASCRIPT_ENGINE, script, true, max)
                .eval(b -> {
                    b.put("content", "Hello");
                    b.put("metadata", new Properties());
                });
    }

    @Test
    void testSandboxedScriptWorksWithItsObjects() throws DocHandlerException {
        var metadata = new Properties();
        metadata.add("title", "A title");
        var runner = new ScriptRunner<>(JAVASCRIPT_ENGINE,
                "metadata.add('seen', content.toUpperCase());"
                        + "returnValue = content + ' ' + metadata.getString('title');",
                true, 1000);
        var result = runner.eval(b -> {
            b.put("content", "hi");
            b.put("metadata", metadata);
        });
        assertThat(result).isEqualTo("hi A title");
        assertThat(metadata.getString("seen")).isEqualTo("HI");
    }

    @Test
    void testSandboxedScriptCannotLookUpJavaClasses() {
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> sandboxed("returnValue = Java.type('java.io.File')"
                        + ".listRoots().length;", 1000));
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> sandboxed("returnValue = Packages.java.lang.System"
                        + ".getProperty('user.home');", 1000));
    }

    @Test
    void testSandboxedScriptCannotReachClassesThroughItsObjects() {
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> sandboxed("returnValue = content.getClass()"
                        + ".forName('java.lang.Runtime');", 1000));
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> sandboxed("returnValue = metadata.getClass()"
                        + ".getClassLoader();", 1000));
    }

    @Test
    void testSandboxedScriptCannotGetAFileOrAClassOutOfItsFields() {
        // Properties can turn a value into a file or a class
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> sandboxed("metadata.set('p', '/tmp/x');"
                        + "returnValue = metadata.getFile('p').exists();",
                        1000));
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> sandboxed("metadata.set('c', 'java.lang.Runtime');"
                        + "returnValue = metadata.getClass('c');", 1000));
    }

    @Test
    void testSandboxedScriptCanWriteAndReadTypedValues()
            throws DocHandlerException {
        var runner = new ScriptRunner<>(JAVASCRIPT_ENGINE,
                "metadata.set('n', 41); metadata.add('n', 1);"
                        + "returnValue = metadata.getString('n') + ','"
                        + " + metadata.getStrings('n').size() + ','"
                        + " + metadata.containsKey('n') + ','"
                        + " + metadata.getLong('n');",
                true, 1000);
        assertThat(runner.eval(b -> b.put("metadata", new Properties())))
                .isEqualTo("41,2,true,41");
    }

    @Test
    void testSandboxedScriptCanReadListsOfValues()
            throws DocHandlerException {
        var metadata = new Properties();
        metadata.add("tag", "a", "b", "c");
        var runner = new ScriptRunner<>(JAVASCRIPT_ENGINE,
                "returnValue = metadata.getStrings('tag').size() + ':'"
                        + " + metadata.getStrings('tag').get(1);",
                true, 1000);
        assertThat(runner.eval(b -> b.put("metadata", metadata)))
                .isEqualTo("3:b");
    }

    @Test
    void testUnsandboxedScriptCanStillLookUpJavaClasses()
            throws DocHandlerException {
        var runner = new ScriptRunner<>(JAVASCRIPT_ENGINE,
                "returnValue = Java.type('java.io.File').separator.length;");
        assertThat(runner.eval(null)).isNotNull();
    }

    @Test
    void testSandboxedEndlessLoopIsStoppedAndRunnerKeepsWorking()
            throws DocHandlerException {
        var runner = new ScriptRunner<>(JAVASCRIPT_ENGINE,
                "if (content == 'loop') { while (true) { var x = 1; } }"
                        + "returnValue = 'done';",
                true, 100_000);
        assertThatExceptionOfType(DocHandlerException.class).isThrownBy(
                () -> runner.eval(b -> b.put("content", "loop")))
                .withMessageContaining("statements");
        // The next document is not affected
        assertThat(runner.eval(b -> b.put("content", "ok")))
                .isEqualTo("done");
        assertThat(runner.eval(b -> b.put("content", "ok")))
                .isEqualTo("done");
    }

    @Test
    void testOnlyJavaScriptCanBeSandboxed() {
        assertThatExceptionOfType(IllegalArgumentException.class)
                .isThrownBy(() -> new ScriptRunner<>(
                        VELOCITY_ENGINE, "#set($a = 1)", true, 0));
    }
}
