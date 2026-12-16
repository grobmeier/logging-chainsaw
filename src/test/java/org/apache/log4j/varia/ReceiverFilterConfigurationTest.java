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

import java.awt.BorderLayout;
import java.beans.PropertyDescriptor;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.apache.log4j.chainsaw.prefs.SettingsManager;
import org.apache.log4j.chainsaw.receivers.PluginPropertyEditorPanel;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReceiverFilterConfigurationTest {
    @Rule
    public TemporaryFolder home = new TemporaryFolder();

    @Test
    public void invalidSavedFilterStopsReceiverConfiguration() {
        String previous = System.setProperty("user.home", home.getRoot().getAbsolutePath());
        try {
            SettingsManager settings = new SettingsManager();
            LogFilePatternReceiver receiver = new LogFilePatternReceiver();
            receiver.setName("example");
            settings.saveSettingsForReceiver(receiver);
            settings.getSettingsForReceiverTab("example").setProperty("receiver.filterExpression", "LEVEL >=");
            IllegalArgumentException error =
                    assertThrows(IllegalArgumentException.class, () -> settings.loadSettingsForReceiver(receiver));
            assertTrue(error.getMessage().contains("LEVEL >="));
            settings.getSettingsForReceiverTab("example").setProperty("receiver.filterExpression", "LEVEL >= WARN");
            settings.loadSettingsForReceiver(receiver);
            assertEquals("LEVEL >= WARN", receiver.getFilterExpression());
        } finally {
            System.setProperty("user.home", previous);
        }
    }

    @Test
    public void showsInvalidFilterInEditorUntilCorrected() throws Exception {
        PropertyDescriptor filter = new PropertyDescriptor("filterExpression", LogFilePatternReceiver.class);
        SwingUtilities.invokeAndWait(() -> {
            PluginPropertyEditorPanel editor = new PluginPropertyEditorPanel();
            LogFilePatternReceiver receiver = new LogFilePatternReceiver();
            editor.setReceiverAndProperties(receiver, new PropertyDescriptor[] {filter});
            BorderLayout layout = (BorderLayout) editor.getLayout();
            JScrollPane scroll = (JScrollPane) layout.getLayoutComponent(BorderLayout.CENTER);
            JTable table = (JTable) scroll.getViewport().getView();
            assertTrue(table.editCellAt(0, 1));
            ((JTextField) table.getEditorComponent()).setText("LEVEL >=");
            assertFalse(editor.finishEditing());
            assertNull(receiver.getFilterExpression());
            assertEquals("LEVEL >=", table.getValueAt(0, 1));
            JLabel error = (JLabel) layout.getLayoutComponent(BorderLayout.SOUTH);
            assertTrue(error.isVisible());
            assertTrue(error.getText().contains("LEVEL >="));
            assertTrue(table.editCellAt(0, 1));
            ((JTextField) table.getEditorComponent()).setText("LEVEL >= WARN");
            assertTrue(editor.finishEditing());
            assertEquals("LEVEL >= WARN", receiver.getFilterExpression());
            assertFalse(error.isVisible());
        });
    }
}
