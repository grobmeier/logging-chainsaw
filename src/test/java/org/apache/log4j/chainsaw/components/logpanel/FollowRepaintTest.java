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
package org.apache.log4j.chainsaw.components.logpanel;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.time.Instant;
import java.util.List;
import javax.swing.*;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEventBuilder;
import org.apache.log4j.chainsaw.logevents.Level;
import org.apache.log4j.chainsaw.logui.LogUI;
import org.apache.log4j.chainsaw.prefs.SettingsManager;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FollowRepaintTest {
    @Rule
    public TemporaryFolder home = new TemporaryFolder();

    private LogUI ui;
    private LogPanel panel;
    private JTable table;

    static class Viewport extends JViewport {
        int scrolls;

        @Override
        public void scrollRectToVisible(java.awt.Rectangle rect) {
            scrolls++;
            super.scrollRectToVisible(rect);
        }
    }

    static class Paints extends RepaintManager {
        int thumbnails;

        @Override
        public void addDirtyRegion(JComponent c, int x, int y, int w, int h) {
            if (c instanceof LogPanel.AbstractEventMatchThumbnail && w > 0 && h > 0) thumbnails++;
            super.addDirtyRegion(c, x, y, w, h);
        }
    }

    @Test
    public void followsBurstsWithoutRepaintingEmptyThumbnails() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        var original = System.getProperty("user.home");
        System.setProperty("user.home", home.getRoot().getAbsolutePath());
        var previous = RepaintManager.currentManager((Component) null);
        var paints = new Paints();
        var viewport = new Viewport();
        var counts = new java.util.ArrayList<String>();
        try {
            var file = home.newFile("follow.log");
            SwingUtilities.invokeAndWait(() -> {
                RepaintManager.setCurrentManager(paints);
                ui = new LogUI(new SettingsManager());
                ui.activateViewer();
                ui.openLogFile(file, false);
            });
            SwingUtilities.invokeAndWait(() -> {
                panel = ui.getCurrentLogPanel();
                if (!panel.isScrollToBottom()) panel.toggleScrollToBottom();
                table = visible(panel, JTable.class);
                assertNotNull(table);
                var scrollPane = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, table);
                scrollPane.setViewport(viewport);
                viewport.setView(table);
                var initial = new java.util.ArrayList<ChainsawLoggingEvent>();
                for (int i = 0; i < 100; i++) initial.add(event("start " + i));
                panel.receiveChainsawEventBatch(initial);
            });
            drain();
            SwingUtilities.invokeAndWait(() -> {
                paints.thumbnails = 0;
                for (var c : ui.getStatusBar().getComponents()) {
                    if (c instanceof JLabel)
                        c.addPropertyChangeListener("text", e -> {
                            String text = String.valueOf(e.getNewValue());
                            if (text.startsWith("Filtered/Total:")) counts.add(text);
                        });
                }
                viewport.scrolls = 0;
                for (int i = 0; i < 5; i++) panel.receiveChainsawEventBatch(List.of(event("new " + i)));
                assertEquals("empty thumbnails", 0, paints.thumbnails);
            });
            drain();
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(105, table.getRowCount());
                assertEquals(List.of("Filtered/Total: 105:105"), counts);
                assertEquals(104, table.getSelectedRow());
                assertTrue(table.getVisibleRect().intersects(table.getCellRect(104, 0, true)));
                assertEquals("one scroll per burst", 1, viewport.scrolls);
                panel.receiveChainsawEventBatch(List.of(event("pending")));
                panel.toggleScrollToBottom();
                viewport.scrolls = 0;
                table.setRowSelectionInterval(3, 3);
                panel.receiveChainsawEventBatch(List.of(event("off")));
            });
            drain();
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(3, table.getSelectedRow());
                assertEquals("a cancelled follow must not scroll", 0, viewport.scrolls);
                paints.thumbnails = 0;
                panel.receiveChainsawEventBatch(List.of(new ChainsawLoggingEventBuilder()
                        .setLogger("test")
                        .setLevel(Level.ERROR)
                        .setTimestamp(Instant.ofEpochMilli(1000))
                        .setMessage("important")
                        .create()));
                assertTrue("draw the first marker", paints.thumbnails > 0);
                paints.thumbnails = 0;
                panel.receiveChainsawEventBatch(List.of(event("more")));
                assertTrue("reposition markers when the table grows", paints.thumbnails > 0);
                paints.thumbnails = 0;
                panel.clearEvents();
                assertTrue("erase the last marker", paints.thumbnails > 0);
            });
            drain();
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Filtered/Total: 0:0", counts.get(counts.size() - 1));
                assertEquals(-1, table.getSelectedRow());
                assertFalse(java.util.Arrays.stream(ui.getStatusBar().getComponents())
                        .filter(c -> c instanceof JLabel)
                        .map(c -> ((JLabel) c).getText())
                        .anyMatch(text -> text != null && text.matches("[0-9]+")));
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                RepaintManager.setCurrentManager(previous);
                if (ui != null) {
                    ui.getAllReceivers().forEach(receiver -> receiver.shutdown());
                    ui.dispose();
                }
            });
            System.setProperty("user.home", original);
        }
    }

    private static void drain() throws Exception {
        for (int i = 0; i < 4; i++) SwingUtilities.invokeAndWait(() -> {});
    }

    private static <T> T visible(Container parent, Class<T> type) {
        for (Component child : parent.getComponents()) {
            if (child.isShowing() && type.isInstance(child)) return type.cast(child);
            if (child instanceof Container) {
                T match = visible((Container) child, type);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static ChainsawLoggingEvent event(String message) {
        return new ChainsawLoggingEventBuilder()
                .setLogger("test")
                .setLevel(Level.INFO)
                .setTimestamp(Instant.ofEpochMilli(1000))
                .setMessage(message)
                .create();
    }
}
