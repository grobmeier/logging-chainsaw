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
package org.apache.log4j.chainsaw.receiver;

import com.owlike.genson.Genson;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEventBuilder;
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
    private static final Pattern CLASS_NAME = Pattern.compile("[\\w.$]++");

    private static final Genson JSON = new Genson();
    private final String source;
    String journalCursor;
    private final StringBuilder message = new StringBuilder();
    private Header pending;

    private static final class Header {
        final ChainsawLoggingEventBuilder builder;
        final int bodyOffset;

        Header(ChainsawLoggingEventBuilder builder, int bodyOffset) {
            this.builder = builder;
            this.bodyOffset = bodyOffset;
        }
    }

    TextLogParser(String source) {
        this.source = source;
    }

    boolean hasPending() {
        return pending != null;
    }

    // A header completes the previous event. Plain lines can be delivered immediately.
    void accept(String line, List<ChainsawLoggingEvent> output) {
        journalCursor = null;
        if (line.startsWith("{") && line.contains("\"__REALTIME_TIMESTAMP\"")) {
            ChainsawLoggingEvent event = journalEntry(line);
            if (event != null) {
                finish(output);
                output.add(event);
                return;
            }
        }

        Header header = header(line);
        boolean throwable = isThrowable(line);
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

    private ChainsawLoggingEvent journalEntry(String line) {
        Map<?, ?> fields;
        long micros;
        try {
            fields = JSON.deserialize(line, Map.class);
            micros = Long.parseLong(String.valueOf(fields.get("__REALTIME_TIMESTAMP")));
        } catch (RuntimeException invalid) {
            return null;
        }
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
        if (pending != null) {
            output.add(pending.builder
                    .setMessage(message.toString(), pending.bodyOffset)
                    .create());
            pending = null;
            message.setLength(0);
        }
    }

    private static boolean isThrowable(String line) {
        if (line.startsWith("Exception in thread \"")) {
            return true;
        }
        int colon = line.indexOf(':');
        String type = colon < 0 ? line : line.substring(0, colon);
        return (type.endsWith("Exception") || type.endsWith("Error") || type.endsWith("Throwable"))
                && CLASS_NAME.matcher(type).matches();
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
