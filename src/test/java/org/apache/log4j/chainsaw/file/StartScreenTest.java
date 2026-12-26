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
package org.apache.log4j.chainsaw.file;

import static org.junit.Assert.*;

import java.awt.*;
import java.io.File;
import javax.swing.*;
import org.apache.log4j.chainsaw.logui.LogUI;
import org.apache.log4j.chainsaw.prefs.SettingsManager;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class StartScreenTest {
    @Rule
    public TemporaryFolder home = new TemporaryFolder();

    private String previous;
    private LogUI ui;

    @Before
    public void start() throws Exception {
        previous = System.getProperty("user.home");
        Assume.assumeFalse(GraphicsEnvironment.isHeadless());
        System.setProperty("user.home", home.getRoot().getAbsolutePath());
        new BookmarkLibrary(SettingsManager.getSettingsDirectory().toPath())
                .addFile("Saved checkout", home.newFile("checkout.log").toPath(), false);
        SwingUtilities.invokeAndWait(() -> {
            ui = new LogUI(new SettingsManager());
            ui.activateViewer();
        });
    }

    @After
    public void close() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (ui != null) {
                ui.getSources().forEach(source -> source.shutdown());
                ui.dispose();
            }
        });
        System.setProperty("user.home", previous);
    }

    @Test
    public void opensInternalLogsOnlyFromViewAndReusesTheTab() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var tabs = ui.getTabbedPane();
            assertEquals(1, tabs.getTabCount());
            var menu = ui.getJMenuBar();
            for (int i = 0; i < menu.getMenuCount(); i++) {
                var view = menu.getMenu(i);
                if (view == null || !"View".equals(view.getText())) continue;
                for (var item : view.getMenuComponents()) {
                    if (item instanceof JMenuItem logs && "Chainsaw logs".equals(logs.getText())) {
                        logs.doClick(0);
                        var internal = tabs.getSelectedComponent();
                        assertEquals("Chainsaw logs", tabs.getTitleAt(tabs.getSelectedIndex()));
                        logs.doClick(0);
                        assertEquals(2, tabs.getTabCount());
                        tabs.remove(internal);
                        logs.doClick(0);
                        assertSame(internal, tabs.getSelectedComponent());
                        return;
                    }
                }
            }
            fail("Missing View menu item for Chainsaw logs");
        });
    }

    @Test
    public void openFileHasVisibleContentOnTheNativeButtonFace() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var start = (Container) ui.getTabbedPane().getComponentAt(0);
            var button = (JButton) find(start, "Open file");
            button.setSize(220, 56);
            var image = new java.awt.image.BufferedImage(220, 56, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                button.printAll(graphics);
            } finally {
                graphics.dispose();
            }
            int ink = 0;
            for (int y = 16; y < 40; y++) {
                int background = new Color(image.getRGB(20, y)).getGreen();
                for (int x = 40; x < 180; x++) {
                    if (Math.abs(new Color(image.getRGB(x, y)).getGreen() - background) > 90) ink++;
                }
            }
            assertTrue("Open file icon and label need visible contrast", ink > 80);
        });
    }

    @Test
    public void showsSourcesAndBookmarksWithoutOpeningThem() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var tabs = ui.getTabbedPane();
            assertEquals("Start", tabs.getTitleAt(0));
            var start = (Container) tabs.getComponentAt(0);
            for (String name : new String[] {"Open file", "Docker", "SSH", "Open snapshot", "Saved checkout"}) {
                var button = find(start, name);
                assertNotNull(name, button);
                assertTrue(button.isFocusable());
            }
            assertNotNull(find(start, "Recently opened"));
            assertNotNull(tabs.getDropTarget());
            assertTrue(ui.getSources().isEmpty());
        });
    }

    @Test
    public void recentFilesKeepTheirPathsAndOpeningMode() throws Exception {
        var first = new File(home.newFolder("a,b"), "app.log");
        var second = new File(home.newFolder("b"), "app.log");
        assertTrue(first.createNewFile());
        assertTrue(second.createNewFile());
        SwingUtilities.invokeAndWait(() -> {
            ui.openLogFile(first, false);
            ui.openLogFile(second, true);
            var menu = recent();
            assertEquals(2, menu.getItemCount());
            assertTrue(menu.getItem(0).getText().contains(second.getPath()));
            assertTrue(menu.getItem(1).getText().contains(first.getPath()));
            menu.getItem(1).doClick(0);
            assertEquals(2, menu.getItemCount());
            assertTrue(menu.getItem(0).getText().contains(first.getPath()));
        });
        SwingUtilities.invokeAndWait(
                () -> assertFalse(ui.getCurrentLogPanel().getLogSource().isLive()));
    }

    @Test
    public void historySurvivesRestartAndClearWithoutReopeningAnything() throws Exception {
        var settings = new SettingsManager();
        var history = new org.apache.log4j.chainsaw.prefs.MRUFileList(settings.getGlobalConfiguration());
        for (int i = 0; i < 7; i++) history.opened(new File(home.getRoot(), i + ", ü.log"), i % 2 == 1);
        settings.saveGlobalSettings();
        var restored = new org.apache.log4j.chainsaw.prefs.MRUFileList(new SettingsManager().getGlobalConfiguration());
        assertEquals(5, restored.entries().size());
        assertEquals(history.entries(), restored.entries());
        assertFalse(restored.entries().getFirst().follow());
        restored.clear();
        assertTrue(restored.entries().isEmpty());
    }

    @Test
    public void historyRejectsRemoteRelativeAndAmbiguousEntries() {
        var config = new SettingsManager().getGlobalConfiguration();
        config.setProperty("recent.file.0", "file://host/app.log");
        config.setProperty("recent.file.1", "ssh://example/app.log");
        config.setProperty("recent.file.2", "file:relative.log");
        config.setProperty("recent.file.3", "file:///tmp/../other.log");
        assertTrue(new org.apache.log4j.chainsaw.prefs.MRUFileList(config)
                .entries()
                .isEmpty());
    }

    private JMenu recent() {
        for (var item : ui.getJMenuBar().getMenu(0).getMenuComponents()) {
            if (item instanceof JMenu menu && "Recently opened".equals(menu.getText())) return menu;
        }
        throw new AssertionError("Missing Recently opened menu");
    }

    private static JComponent find(Container box, String text) {
        for (var child : box.getComponents()) {
            if (child instanceof AbstractButton button
                    && text.equals(button.getAccessibleContext().getAccessibleName())) return button;
            if (child instanceof JLabel label && text.equals(label.getText())) return label;
            if (child instanceof Container nested) {
                var result = find(nested, text);
                if (result != null) return result;
            }
        }
        return null;
    }
}
