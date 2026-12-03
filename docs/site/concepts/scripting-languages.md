---
title: Scripting Languages
---

# Scripting Languages

The Importer can run a script on each document, to change its text or fields
(`ScriptTransformer`) or to decide whether a branch applies
(`ScriptCondition`). Which languages you can use depends on the script
engines found on the crawler's classpath.

## What is included

| `engineName` | Language | Notes |
|---|---|---|
| `JavaScript` | ECMAScript 2022 | GraalVM JavaScript. The default. |
| `lua` | Lua 5.2 | Luaj. Small. |
| `velocity` | Apache Velocity | Template language. |

Python is not included. Jython 2.7 (Python 2 only) works if its jar is added,
and GraalPy (Python 3) can be added as described below.

## Adding a language

Scripts run through the standard Java scripting API,
[JSR 223](https://jcp.org/en/jsr/detail?id=223). Engines are found with the Java
service provider mechanism, so supporting a language takes no change to the
crawler:

1. Put the engine's jar, and the jars it depends on, in the crawler's `lib/`
   folder.
2. Set `engineName` in the handler to any name the engine declares.

If the name does not match, the crawler's log lists every engine it detected,
with all their names:

```
Invalid Script Engine "badone". Detected Script Engines are:
	Script Engine: Graal.js (...)
	      Aliases: js, JS, JavaScript, javascript, ...
```

Engines exist for Groovy, JRuby, Jython, Scala and others. Follow each
engine's own documentation for its jars and for how to write scripts in it.

### The values a script is given

Every engine is given the same variables as bindings: `reference`, `content`,
`metadata`, and a few more depending on the handler (see the handler's
reference page). The script gives its result by setting a variable named
`returnValue`. JavaScript and Lua may also give it as the last value of the
script.

### A language with no JSR 223 engine

Some languages offer their own embedding API but no JSR 223 engine. GraalPy,
which runs Python 3, is one: it is used through GraalVM's polyglot `Context`.
You can wrap such a language in a small engine of your own:

1. Write a class implementing `javax.script.ScriptEngineFactory` and one
   implementing `javax.script.ScriptEngine`. The engine creates the
   language's context, copies the bindings into it before running the script,
   and returns the result. GraalVM documents this wrapper in the
   "Compatibility with JSR-223 ScriptEngine" section of its
   [Embedding Languages](https://www.graalvm.org/latest/reference-manual/embed-languages/)
   guide.
2. Add a file named `META-INF/services/javax.script.ScriptEngineFactory` to
   your jar, containing the factory's fully-qualified class name.
3. Put your jar and the language's jars in `lib/`.

The language's jars can be large. GraalPy adds over 100 MB.

## Running scripts in a sandbox

A script is as powerful as the crawler itself. It can call any Java class, read
and write files, open connections and start programs. This is fine when the
people who write the configuration are the people who run the crawler. When
they are not, set `sandboxed` to `true` on `ScriptTransformer` or
`ScriptCondition`:

```yaml
handler:
  class: ScriptTransformer
  sandboxed: true
  maxStatements: 1000000
  script: |
    metadata.add('words', content.split(' ').length);
```

A sandboxed script:

- only has the objects it is given (`content`, `metadata`, ...), and of the
  fields, only the methods that read and write values (`getString`, `set`,
  `add`, ...), not the ones that hand out a file or a class;
- cannot look up Java classes (`Java.type(...)`), nor reach them through the
  objects it is given;
- cannot read or write files, use the network, start programs, read
  environment variables or create threads;
- is stopped when one evaluation runs more than `maxStatements` statements
  (10 million by default), which ends endless loops. The document fails and the
  crawl goes on with the next one.

Limits to know about:

- Only **JavaScript** can be sandboxed. Setting `sandboxed` with another
  `engineName` is a configuration error.
- The **memory** a script uses is not limited. A script that builds huge
  strings or arrays can still use up the crawler's memory.
- The sandbox depends on GraalVM JavaScript. Keep it up to date.
