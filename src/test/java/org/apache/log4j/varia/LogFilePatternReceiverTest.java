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
package org.apache.log4j.varia;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.junit.Test;

public class LogFilePatternReceiverTest {
    private static final String LOG = "INFO app - id1\nWARN app - id2\nERROR app - id3\n";

    // Capture the events before the asynchronous delivery queue.
    private static class Receiver extends LogFilePatternReceiver {
        private final List<String> messages = new ArrayList<>();

        Receiver(String filter) {
            setFileURL("file:///sample.log");
            setLogFormat("LEVEL LOGGER - MESSAGE");
            setFilterExpression(filter);
            initialize();
            createPattern();
        }

        @Override
        public void append(ChainsawLoggingEvent event) {
            messages.add(event.m_message);
        }

        List<String> read(String input) throws IOException {
            messages.clear();
            process(new BufferedReader(new StringReader(input)));
            return List.copyOf(messages);
        }
    }

    @Test
    public void filtersByLevelInSourceOrderIncludingLastEvent() throws IOException {
        List<String> all = new Receiver(null).read(LOG);
        assertEquals(List.of("id1", "id2", "id3"), all);
        assertEquals(all.subList(1, 3), new Receiver("LEVEL >= WARN").read(LOG));
        assertEquals(List.of(), new Receiver("LEVEL >= FATAL").read(LOG));
    }

    @Test
    public void updatesAndClearsFilterBetweenReads() throws IOException {
        Receiver receiver = new Receiver("LEVEL >= WARN");
        receiver.setFilterExpression("LEVEL >= ERROR");
        assertEquals(List.of("id3"), receiver.read(LOG));
        receiver.setFilterExpression("   ");
        assertEquals(List.of("id1", "id2", "id3"), receiver.read(LOG));
        receiver.setFilterExpression("LEVEL >= ERROR");
        receiver.setFilterExpression(null);
        assertEquals(List.of("id1", "id2", "id3"), receiver.read(LOG));
    }

    @Test
    public void rejectsIncompleteComparisonAndKeepsPreviousRule() throws IOException {
        Receiver receiver = new Receiver("LEVEL >= WARN");
        IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> receiver.setFilterExpression("LEVEL >="));
        assertTrue(error.getMessage().contains("LEVEL >="));
        assertTrue(error.getMessage().contains("filter"));
        assertEquals("LEVEL >= WARN", receiver.getFilterExpression());
        assertEquals(List.of("id2", "id3"), receiver.read(LOG));
    }
}
