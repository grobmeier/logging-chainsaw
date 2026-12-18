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

import static org.junit.Assert.*;

import java.awt.Color;
import java.awt.Container;
import java.util.ArrayList;
import javax.swing.*;
import org.apache.log4j.chainsaw.ApplicationPreferenceModel;
import org.apache.log4j.chainsaw.ChainsawColumns;
import org.apache.log4j.chainsaw.ChainsawCyclicBufferTableModel;
import org.apache.log4j.chainsaw.LoggingEventWrapper;
import org.apache.log4j.chainsaw.TableColorizingRenderer;
import org.apache.log4j.chainsaw.color.RuleColorizer;
import org.apache.log4j.chainsaw.components.logpanel.LogPanelPreferenceModel;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEventBuilder;
import org.apache.log4j.chainsaw.prefs.SettingsManager;
import org.apache.log4j.rule.ExpressionRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EventDisplayTest {
    @Test
    public void hidesOnlyRecognisedHeadersAndKeepsOriginalTextSearchable() {
        for (String prefix : new String[] {
            "INFO example.App - ",
            "10:00:00 [main] WARN example.App : ",
            "2026-12-18 10:00:00 ERROR [main] example.App - ",
            "10:00:00 INFO 123 --- [main] example.App : "
        }) {
            var parser = new TextLogParser("source");
            var rows = new ArrayList<ChainsawLoggingEvent>();
            parser.accept(prefix + "failed - retry: now", rows);
            parser.accept("\tat example.Send.run(Send.java:1)", rows);
            parser.accept("plain - text", rows);
            parser.finish(rows);
            String body = "failed - retry: now\n\tat example.Send.run(Send.java:1)";
            var event = rows.get(0);
            assertEquals(prefix + body, event.m_message);
            assertEquals(body, event.getMessageBody());
            assertTrue(ExpressionRule.getRule("MSG ~= 'example.App'").evaluate(event, null));
            assertEquals("plain - text", rows.get(1).getMessageBody());
            var copy = new ChainsawLoggingEventBuilder().copyFromEvent(event);
            assertEquals(body, copy.create().getMessageBody());
            assertEquals("other", copy.setMessage("other").create().getMessageBody());
        }
    }

    @Test
    public void adjacentHeadersKeepIndependentOffsets() {
        var parser = new TextLogParser("source");
        var rows = new ArrayList<ChainsawLoggingEvent>();
        parser.accept("INFO a - first", rows);
        parser.accept("10:00:00 [main] ERROR example.App -  indented", rows);
        parser.accept("99:99:99 [main] WARN example.App - invalid", rows);
        parser.finish(rows);
        assertEquals("first", rows.get(0).getMessageBody());
        assertEquals(" indented", rows.get(1).getMessageBody());
        assertEquals("99:99:99 [main] WARN example.App - invalid", rows.get(2).getMessageBody());
    }

    @Rule
    public TemporaryFolder home = new TemporaryFolder();

    @Test
    public void tableShowsBodyAndEmphasizesOnlyTheLevelForDefaultWarnings() throws Exception {
        org.junit.Assume.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        String original = System.getProperty("user.home");
        System.setProperty("user.home", home.getRoot().getAbsolutePath());
        try {
            SwingUtilities.invokeAndWait(() -> {
                var settings = new SettingsManager();
                var config = settings.getGlobalConfiguration();
                var colors = new RuleColorizer();
                var model = new ChainsawCyclicBufferTableModel(5, colors, "display");
                var table = new JTable(model);
                var renderer = new TableColorizingRenderer(
                        settings,
                        colors,
                        model,
                        new LogPanelPreferenceModel(config),
                        new ApplicationPreferenceModel(config),
                        true);
                var parser = new TextLogParser("source");
                var events = new ArrayList<ChainsawLoggingEvent>();
                String raw = "10:00:00 [main] WARN example.App - retrying";
                parser.accept(raw, events);
                parser.finish(events);
                var row = new LoggingEventWrapper(events.get(0));
                model.isAddRow(row);
                int message = ChainsawColumns.INDEX_MESSAGE_COL_NAME - 1;
                int level = ChainsawColumns.INDEX_LEVEL_COL_NAME - 1;
                var cell = (Container) renderer.getTableCellRendererComponent(table, raw, false, false, 0, message);
                assertEquals("retrying", ((JTextPane) cell.getComponent(0)).getText());
                assertEquals(raw, model.getValueAt(0, message));
                assertEquals(table.getBackground(), cell.getBackground());
                var severity =
                        (Container) renderer.getTableCellRendererComponent(table, "WARN", false, false, 0, level);
                assertNotEquals(cell.getBackground(), severity.getBackground());
                assertTrue(severity.getComponent(0).getFont().isBold());
                row.updateColorRuleColors(Color.MAGENTA, Color.WHITE);
                var custom = renderer.getTableCellRendererComponent(table, raw, false, false, 0, message);
                assertEquals(Color.MAGENTA, custom.getBackground());
            });
        } finally {
            System.setProperty("user.home", original);
        }
    }
}
