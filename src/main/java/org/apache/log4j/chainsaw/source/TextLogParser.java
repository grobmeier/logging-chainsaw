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

import com.owlike.genson.Genson;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEventBuilder;
import org.apache.log4j.chainsaw.logevents.JavaStackTrace;
import org.apache.log4j.chainsaw.logevents.Level;

/** Recognises each header independently, since one stream can contain several layouts. */
final class TextLogParser {
    private static final String LEVEL = "(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)";
    private static final String THREAD = "\\[([^\\]]++)\\]";
    private static final String LOGGER = "([\\w.$-]++)\\s++[-:] ?";
    private static final Pattern SIMPLE = Pattern.compile(LEVEL + "\\s++" + LOGGER);
    private static final Pattern TIME = Pattern.compile(
            "((?:\\d{4}-\\d\\d-\\d\\d[T ])?\\d\\d:\\d\\d:\\d\\d(?:[.,]\\d{1,9})?(?:Z|[+-]\\d\\d:\\d\\d)?)\\s++");
    private static final Pattern THREAD_FIRST = Pattern.compile(THREAD + "\\s++" + LEVEL + "\\s++" + LOGGER);
    private static final String BOOT_PREFIX = LEVEL + "\\s++\\d++\\s++---\\s++";
    private static final String THREAD_LOGGER = THREAD + "\\s++" + LOGGER;
    private static final List<Pattern> LEVEL_FIRST = List.of(
            Pattern.compile(LEVEL + "\\s++" + THREAD_LOGGER),
            Pattern.compile(BOOT_PREFIX + THREAD_LOGGER),
            Pattern.compile(BOOT_PREFIX + "\\[[^\\]]*+\\]\\s++" + THREAD_LOGGER));

    private static final Genson JSON = new Genson();
    private final String source;
    String journalCursor;
    private final StringBuilder message = new StringBuilder();
    private Header pending;
    private JulHeader julHeader;
    private String julLevel;

    static final class Header {
        final ChainsawLoggingEventBuilder builder;
        final int bodyOffset;

        Header(ChainsawLoggingEventBuilder builder, int bodyOffset) {
            this.builder = builder;
            this.bodyOffset = bodyOffset;
        }
    }

    private final JavaLayout layout;

    TextLogParser(String source) {
        this(source, null);
    }

    TextLogParser(String source, JavaLayout layout) {
        this.layout = layout;
        this.source = source;
    }

    boolean hasPending() {
        return pending != null || julHeader != null;
    }

    // A header completes the previous event. Plain lines can be delivered immediately.
    void accept(String line, List<ChainsawLoggingEvent> output) {
        journalCursor = null;
        if (julHeader != null) {
            int colon = line.indexOf(':');
            if (colon > 0 && colon <= 20) {
                String label = line.substring(0, colon);
                var builder = julHeader.event(label, source);
                if (builder != null) {
                    message.append(julHeader.line).append('\n');
                    pending = new Header(builder, message.length());
                    message.append(line);
                    julLevel = label;
                    julHeader = null;
                    return;
                }
            }
            finish(output);
        }
        if (layout == null) {
            JulHeader candidate = JulHeader.parse(line);
            if (candidate != null) {
                finish(output);
                julHeader = candidate;
                return;
            }
        }
        if (julLevel != null && line.isEmpty() && message.indexOf("\n", pending.bodyOffset) >= 0) {
            finish(output);
            return;
        }
        if (layout == null && line.stripLeading().startsWith("{")) {
            finish(output);
            ChainsawLoggingEvent event = jsonEntry(line);
            if (event == null) {
                event = new ChainsawLoggingEventBuilder()
                        .setTimestamp(Instant.now())
                        .setLogger(source)
                        .setLevel(Level.INFO)
                        .setMessage(line)
                        .create();
            }
            output.add(event);
            return;
        }

        Header header = layout == null ? header(line) : layout.match(line);
        boolean throwable = JavaStackTrace.isThrowable(line);
        if (header == null
                && pending != null
                && message.length() + line.length() < 1024 * 1024
                && (throwable
                        || line.startsWith("\t")
                        || line.startsWith(" ")
                        || line.startsWith("Caused by:")
                        || line.startsWith("Suppressed:"))) {
            message.append('\n').append(line);
            return;
        }
        finish(output);
        if (header == null) {
            var plain = new ChainsawLoggingEventBuilder()
                    .setTimestamp(Instant.now())
                    .setLogger(source)
                    .setLevel(throwable ? Level.ERROR : Level.INFO);
            if (!throwable) {
                output.add(plain.setMessage(line).create());
                return;
            }
            header = new Header(plain, 0);
        }
        pending = header;
        message.append(line);
    }

    // Genson reads the first value even when another value follows on the same line.
    private static boolean singleObject(String line) {
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted && c == '\\') {
                i++;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (!quoted && (c == '{' || c == '[')) {
                if (++depth > 64) return false;
            } else if (!quoted && (c == '}' || c == ']') && --depth == 0) {
                return c == '}' && line.substring(i + 1).isBlank();
            }
        }
        return false;
    }

    private ChainsawLoggingEvent jsonEntry(String line) {
        if (!singleObject(line)) return null;
        try {
            Map<?, ?> fields = JSON.deserialize(line, Map.class);
            if (fields.containsKey("__REALTIME_TIMESTAMP")) {
                long micros = Long.parseLong(String.valueOf(fields.get("__REALTIME_TIMESTAMP")));
                return journalEntry(fields, micros);
            }
            return fields.containsKey("@timestamp") ? ecsEntry(fields) : log4jEntry(fields);
        } catch (RuntimeException invalid) {
            // Keep the original line when parsing or field conversion fails.
            return null;
        }
    }

    private static String ecsField(Map<?, ?> fields, String key) {
        if (fields.containsKey(key)) return (String) fields.get(key);
        Object value = fields;
        for (String part : key.split("\\.")) {
            if (!(value instanceof Map)) return null;
            value = ((Map<?, ?>) value).get(part);
        }
        return (String) value;
    }

    private static ChainsawLoggingEvent ecsEntry(Map<?, ?> fields) {
        String logger = ecsField(fields, "log.logger");
        String severity = ecsField(fields, "log.level");
        String message = (String) fields.get("message");
        if (message == null || logger == null || severity == null) return null;
        String stack = ecsField(fields, "error.stack_trace");
        if (stack != null && !stack.isBlank()) message += "\n" + stack;
        var builder = new ChainsawLoggingEventBuilder()
                .setTimestamp(Instant.parse((String) fields.get("@timestamp")))
                .setLevelFromString(severity.toUpperCase(Locale.ROOT))
                .setLogger(logger)
                .setThreadName(ecsField(fields, "process.thread.name"))
                .setMessage(message);
        for (String key : List.of("trace.id", "span.id", "transaction.id")) {
            String value = ecsField(fields, key);
            if (value != null) builder.addMDCEntry(key, value);
        }
        String service = ecsField(fields, "service.name");
        if (service != null) builder.addMDCEntry("service.name", service);
        var event = builder.create();
        if (service != null) event.setProperty("SERVICE", service);
        return event;
    }

    private static ChainsawLoggingEvent log4jEntry(Map<?, ?> fields) {
        if (!(fields.get("message") instanceof String)
                || !(fields.get("loggerName") instanceof String)
                || !(fields.get("level") instanceof String)) return null;
        Instant timestamp;
        if (fields.get("instant") instanceof Map) {
            Map<?, ?> instant = (Map<?, ?>) fields.get("instant");
            long seconds = Long.parseLong(String.valueOf(instant.get("epochSecond")));
            int nanos = Integer.parseInt(String.valueOf(instant.get("nanoOfSecond")));
            if (nanos < 0 || nanos >= 1000000000) return null;
            timestamp = Instant.ofEpochSecond(seconds, nanos);
        } else {
            timestamp = Instant.ofEpochMilli(Long.parseLong(String.valueOf(fields.get("timeMillis"))));
        }
        var builder = new ChainsawLoggingEventBuilder()
                .setTimestamp(timestamp)
                .setLevelFromString((String) fields.get("level"))
                .setLogger((String) fields.get("loggerName"))
                .setThreadName((String) fields.get("thread"))
                .setMessage((String) fields.get("message"));
        if (fields.get("contextMap") != null) {
            Map<?, ?> context = (Map<?, ?>) fields.get("contextMap");
            for (var entry : context.entrySet()) {
                builder.addMDCEntry((String) entry.getKey(), (String) entry.getValue());
            }
        }
        return builder.create();
    }

    private ChainsawLoggingEvent journalEntry(Map<?, ?> fields, long micros) {
        String text = journalMessage(fields.get("MESSAGE"));
        if (text == null && fields.get("__CURSOR") instanceof String) {
            text = "[Journal message unavailable]";
        }
        if (text == null) {
            return null;
        }
        String priority = String.valueOf(fields.get("PRIORITY"));
        Level level = Level.INFO;
        if (priority.matches("[0-3]")) {
            level = Level.ERROR;
        } else if ("4".equals(priority)) {
            level = Level.WARN;
        } else if ("7".equals(priority)) {
            level = Level.DEBUG;
        }
        ChainsawLoggingEvent event = new ChainsawLoggingEventBuilder()
                .setTimestamp(Instant.ofEpochSecond(micros / 1000000, micros % 1000000 * 1000))
                .setLogger(source)
                .setLevel(level)
                .setMessage(text)
                .create();
        // For manager messages UNIT identifies the subject, while _SYSTEMD_UNIT can be init.scope.
        Object unit = fields.get("_SYSTEMD_UNIT");
        if (unit == null || "init.scope".equals(unit)) {
            unit = fields.get("UNIT");
        }
        if (unit instanceof String && !((String) unit).isBlank()) {
            event.setProperty("SERVICE", (String) unit);
        }
        if (fields.get("__CURSOR") instanceof String) {
            journalCursor = (String) fields.get("__CURSOR");
        }
        return event;
    }

    // journalctl encodes messages with control characters as arrays of unsigned bytes.
    private static String journalMessage(Object value) {
        if (value instanceof String) {
            return (String) value;
        }
        if (!(value instanceof List)) {
            return null;
        }
        List<?> numbers = (List<?>) value;
        byte[] bytes = new byte[numbers.size()];
        int index = 0;
        for (Object number : numbers) {
            if (!(number instanceof Long || number instanceof Integer)) {
                return null;
            }
            long octet = ((Number) number).longValue();
            if (octet < 0 || octet > 255) {
                return null;
            }
            bytes[index++] = (byte) octet;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    void finish(List<ChainsawLoggingEvent> output) {
        if (julHeader != null) {
            output.add(new ChainsawLoggingEventBuilder()
                    .setTimestamp(Instant.now())
                    .setLogger(source)
                    .setLevel(Level.INFO)
                    .setMessage(julHeader.line)
                    .create());
            julHeader = null;
        }
        if (pending != null) {
            var event = pending.builder
                    .setMessage(message.toString(), pending.bodyOffset)
                    .create();
            if (julLevel != null) {
                event.setProperty("JUL_LEVEL", julLevel);
                julLevel = null;
            }
            output.add(event);
            pending = null;
            message.setLength(0);
        }
    }

    private Header header(String line) {
        Matcher simple = SIMPLE.matcher(line);
        if (simple.lookingAt()) {
            return new Header(
                    new ChainsawLoggingEventBuilder()
                            .setTimestamp(Instant.now())
                            .setLevelFromString(simple.group(1))
                            .setLogger(simple.group(2)),
                    simple.end());
        }
        Matcher time = TIME.matcher(line);
        if (!time.lookingAt()) {
            return null;
        }
        Matcher fields = THREAD_FIRST.matcher(line).region(time.end(), line.length());
        boolean threadFirst = fields.lookingAt();
        if (!threadFirst) {
            boolean found = false;
            for (Pattern layout : LEVEL_FIRST) {
                fields = layout.matcher(line).region(time.end(), line.length());
                if (fields.lookingAt()) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return null;
            }
        }
        try {
            return new Header(
                    new ChainsawLoggingEventBuilder()
                            .setTimestamp(timestamp(time.group(1)))
                            .setLevelFromString(fields.group(threadFirst ? 2 : 1))
                            .setThreadName(fields.group(threadFirst ? 1 : 2).trim())
                            .setLogger(fields.group(3)),
                    fields.end());
        } catch (DateTimeParseException invalidTime) {
            return null;
        }
    }

    private static Instant timestamp(String value) {
        String iso = value.replace(',', '.').replace(' ', 'T');
        ZoneId zone = ZoneId.systemDefault();
        if (iso.charAt(2) == ':') {
            return LocalTime.parse(iso).atDate(LocalDate.now(zone)).atZone(zone).toInstant();
        }
        if (iso.endsWith("Z") || iso.indexOf('+', 11) >= 0 || iso.indexOf('-', 11) >= 0) {
            return OffsetDateTime.parse(iso).toInstant();
        }
        return LocalDateTime.parse(iso).atZone(zone).toInstant();
    }
}
