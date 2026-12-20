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

import java.awt.*;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import org.apache.log4j.chainsaw.source.JavaLayout;

final class LayoutPreview extends JPanel {
    final JComboBox<String> dialect = new JComboBox<>(new String[] {"Log4j 2", "Logback"});
    final JTextField pattern = new JTextField("%d{HH:mm:ss.SSS} [%thread] %-5level %logger - %msg%n", 45);
    final JTextArea samples = new JTextArea(5, 65);
    final DefaultTableModel results = new DefaultTableModel(new String[] {"Raw line", "Parsed fields"}, 0);
    private final JLabel status = new JLabel();
    private JavaLayout approved;

    LayoutPreview() {
        super(new BorderLayout(6, 8));
        JPanel options = new JPanel(new BorderLayout(6, 6));
        options.add(dialect, BorderLayout.WEST);
        options.add(pattern, BorderLayout.CENTER);
        JButton preview = new JButton("Preview");
        preview.addActionListener(e -> preview());
        options.add(preview, BorderLayout.EAST);
        options.add(
                new JLabel("Paste sample lines below. Times without a date use today in the local time zone."),
                BorderLayout.SOUTH);
        add(options, BorderLayout.NORTH);
        JPanel rows = new JPanel(new GridLayout(2, 1, 0, 6));
        rows.add(new JScrollPane(samples));
        JTable table = new JTable(results) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        var renderer = new javax.swing.table.DefaultTableCellRenderer();
        renderer.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, renderer);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.getColumnModel().getColumn(0).setPreferredWidth(340);
        table.getColumnModel().getColumn(1).setPreferredWidth(450);
        table.setPreferredScrollableViewportSize(new Dimension(790, 105));
        rows.add(new JScrollPane(table));
        add(rows, BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);
        DocumentListener edits = new DocumentListener() {
            public void changedUpdate(DocumentEvent e) {
                resetPreview();
            }

            public void insertUpdate(DocumentEvent e) {
                resetPreview();
            }

            public void removeUpdate(DocumentEvent e) {
                resetPreview();
            }
        };
        pattern.getDocument().addDocumentListener(edits);
        samples.getDocument().addDocumentListener(edits);
        dialect.addActionListener(e -> resetPreview());
        resetPreview();
    }

    private void resetPreview() {
        approved = null;
        results.setRowCount(0);
        status.setText("Preview a matching header before selecting a source.");
    }

    JavaLayout approvedLayout() {
        return approved;
    }

    void preview() {
        resetPreview();
        if (samples.getDocument().getLength() > 32768) {
            status.setText("Use at most 32,768 sample characters.");
            return;
        }
        try {
            JavaLayout layout = JavaLayout.compile(
                    dialect.getSelectedIndex() == 0 ? JavaLayout.Dialect.LOG4J2 : JavaLayout.Dialect.LOGBACK,
                    pattern.getText());
            int matches = 0;
            for (String line : samples.getText().lines().limit(100).toArray(String[]::new)) {
                String fields = layout.preview(line);
                if (fields != null) matches++;
                results.addRow(new Object[] {line, fields == null ? "Raw line" : fields});
            }
            if (matches > 0) approved = layout;
            status.setText(matches + " matching headers in the first " + results.getRowCount()
                    + " lines. Unmatched text stays readable.");
        } catch (IllegalArgumentException ex) {
            status.setText(ex.getMessage());
        }
    }
}
