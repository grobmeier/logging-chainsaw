/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to you under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.log4j.chainsaw.source;

import de.grobmeier.jjson.stream.JsonCursor;
import de.grobmeier.jjson.stream.JsonReadLimits;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Read one JSON Lines object. Validate unused values without building their object trees. */
final class JsonLogReader extends JsonCursor {
    private static final JsonReadLimits LIMITS = new JsonReadLimits(64, Integer.MAX_VALUE, Integer.MAX_VALUE);
    private static final Set<String> FIELDS = Set.of(
            "instant",
            "timeMillis",
            "level",
            "loggerName",
            "message",
            "thread",
            "contextMap",
            "__REALTIME_TIMESTAMP",
            "__CURSOR",
            "MESSAGE",
            "PRIORITY",
            "UNIT",
            "_SYSTEMD_UNIT",
            "@timestamp",
            "log.level",
            "log.logger",
            "process.thread.name",
            "error.stack_trace",
            "service.name",
            "trace.id",
            "span.id",
            "transaction.id",
            "log",
            "process",
            "error",
            "service",
            "trace",
            "span",
            "transaction");
    private static final Map<String, Set<String>> CHILDREN = Map.of(
            "instant", Set.of("epochSecond", "nanoOfSecond"),
            "log", Set.of("level", "logger"),
            "process", Set.of("thread"),
            "thread", Set.of("name"),
            "service", Set.of("name"),
            "error", Set.of("stack_trace"),
            "trace", Set.of("id"),
            "span", Set.of("id"),
            "transaction", Set.of("id"));

    private final byte[] input;

    private JsonLogReader(byte[] input) {
        super(input, LIMITS);
        this.input = input;
    }

    static Map<String, Object> read(String line) {
        var reader = new JsonLogReader(line.getBytes(StandardCharsets.UTF_8));
        var fields = reader.object(FIELDS, 0);
        reader.finish();
        return fields;
    }

    private Map<String, Object> object(Set<String> keys, int depth) {
        checkDepth(depth);
        expect('{');
        var fields = new HashMap<String, Object>();
        if (take('}')) return fields;
        do {
            String key = readString();
            expect(':');
            if (!keys.contains(key)) {
                skipValue(depth + 1);
                continue;
            }
            if (fields.containsKey(key)) throw duplicateMember();
            fields.put(key, value(key, depth + 1));
        } while (take(','));
        expect('}');
        return fields;
    }

    private Object value(String key, int depth) {
        int offset = valueOffset();
        if (offset >= input.length) throw error("Missing value");
        if (input[offset] == '"') return readString();
        if (takeNull()) return null;
        var children = CHILDREN.get(key);
        if (children != null) {
            if (input[offset] == '{') return object(children, depth);
            // A different layout can use an ECS container name for an unrelated scalar.
            skipValue(depth);
            return null;
        }
        if (key.equals("contextMap")) return context();
        if (key.equals("MESSAGE") && take('[')) return journalBytes();
        return readInteger();
    }

    private Map<String, String> context() {
        expect('{');
        var context = new HashMap<String, String>();
        if (take('}')) return context;
        do {
            String key = readString();
            expect(':');
            if (context.containsKey(key)) throw duplicateMember();
            context.put(key, readStringOrNull());
        } while (take(','));
        expect('}');
        return context;
    }

    // Consume the entire array even for an unavailable message. A resume cursor can follow it.
    private String journalBytes() {
        var bytes = new ByteArrayOutputStream();
        boolean valid = true;
        if (!take(']')) {
            do {
                int start = valueOffset();
                skipValue(2);
                int end = valueOffset();
                while (end > start && input[end - 1] <= ' ') end--;
                int value = 0;
                for (int i = start; i < end && valid; i++) {
                    int digit = input[i] - '0';
                    value = 10 * value + digit;
                    valid = digit >= 0 && digit <= 9 && value <= 255;
                }
                if (valid) bytes.write(value);
            } while (take(','));
            expect(']');
        }
        return valid ? bytes.toString(StandardCharsets.UTF_8) : null;
    }
}
