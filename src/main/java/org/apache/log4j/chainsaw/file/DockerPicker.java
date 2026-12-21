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
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;

final class DockerPicker extends JPanel {
    final JComboBox<DockerBookmark.Context> contexts = new JComboBox<>();
    final JTextField search = new JTextField();
    final JButton open = new JButton("Open logs");
    final JButton save = new JButton("☆ Bookmark and open…");
    private final JButton refresh = new JButton("Refresh");
    private final JLabel status = new JLabel(" ");
    private final DefaultTableModel rows =
            new DefaultTableModel(new String[] {"Container", "Project", "Service", "Image", "State"}, 0);
    final JTable table = new JTable(rows) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(rows);
    private final Supplier<ProcessBuilder> cli;
    private List<DockerBookmark.Container> containers = List.of();
    private int request;

    DockerPicker(Supplier<ProcessBuilder> cli) {
        super(new BorderLayout(8, 10));
        this.cli = cli;
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        JPanel bar = new JPanel(new BorderLayout(8, 0));
        var label = new JLabel("Context");
        label.setLabelFor(contexts);
        bar.add(label, BorderLayout.WEST);
        bar.add(contexts, BorderLayout.CENTER);
        bar.add(refresh, BorderLayout.EAST);
        JPanel top = new JPanel(new BorderLayout(0, 10));
        top.add(bar, BorderLayout.NORTH);
        search.putClientProperty("JTextField.placeholderText", "Search containers, projects, services or images");
        search.getAccessibleContext().setAccessibleName("Search containers");
        top.add(search, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        table.setRowSorter(sorter);
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2
                        && SwingUtilities.isLeftMouseButton(e)
                        && table.rowAtPoint(e.getPoint()) >= 0) open.doClick();
            }
        });
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(Math.max(28, table.getRowHeight()));
        table.setShowGrid(false);
        table.setPreferredScrollableViewportSize(new Dimension(690, 250));
        table.getColumnModel().getColumn(0).setPreferredWidth(170);
        table.getColumnModel().getColumn(3).setPreferredWidth(180);
        var renderer = new javax.swing.table.DefaultTableCellRenderer();
        renderer.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, renderer);
        add(new JScrollPane(table), BorderLayout.CENTER);
        var bottom = new JPanel(new BorderLayout(0, 10));
        bottom.add(status, BorderLayout.NORTH);
        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        buttons.add(save);
        var cancel = new JButton("Cancel");
        cancel.addActionListener(e -> SwingUtilities.getWindowAncestor(this).dispose());
        buttons.add(cancel);
        buttons.add(open);
        bottom.add(buttons, BorderLayout.SOUTH);
        add(bottom, BorderLayout.SOUTH);
        table.getSelectionModel().addListSelectionListener(e -> selectionChanged());
        selectionChanged();
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void changedUpdate(DocumentEvent e) {
                filter();
            }

            public void insertUpdate(DocumentEvent e) {
                filter();
            }

            public void removeUpdate(DocumentEvent e) {
                filter();
            }
        });
        contexts.addActionListener(e -> selectContext(false));
        refresh.addActionListener(e -> {
            if (contexts.getSelectedItem() == null) load();
            else selectContext(true);
        });
    }

    private void selectionChanged() {
        open.setEnabled(table.getSelectedRow() >= 0);
        save.setEnabled(open.isEnabled());
    }

    private void filter() {
        String term = search.getText().strip();
        sorter.setRowFilter(
                term.isEmpty() ? null : RowFilter.regexFilter("(?iu)" + java.util.regex.Pattern.quote(term)));
        if (table.getRowCount() > 0) table.setRowSelectionInterval(0, 0);
        selectionChanged();
    }

    DockerBookmark.Container selected() {
        return containers.get(table.convertRowIndexToModel(table.getSelectedRow()));
    }

    DockerBookmark temporary() {
        var item = selected();
        return new DockerBookmark(label(item), context().name(), item, false, 250, true, "", "");
    }

    static String label(DockerBookmark.Container item) {
        String name = item.name.replaceAll("[^a-zA-Z0-9_-]", "-");
        return name.substring(0, Math.min(64, name.length()));
    }

    DockerBookmark.Context context() {
        return (DockerBookmark.Context) contexts.getSelectedItem();
    }

    void load() {
        refresh.setEnabled(false);
        status.setText("Reading Docker contexts…");
        new SwingWorker<List<DockerBookmark.Context>, Void>() {
            protected List<DockerBookmark.Context> doInBackground() throws Exception {
                return DockerBookmark.contexts(cli);
            }

            protected void done() {
                refresh.setEnabled(true);
                try {
                    var items = get();
                    var model = new DefaultComboBoxModel<>(items.toArray(DockerBookmark.Context[]::new));
                    model.setSelectedItem(items.stream()
                            .filter(DockerBookmark.Context::current)
                            .findFirst()
                            .orElse(null));
                    contexts.setModel(model);
                    selectContext(false);
                } catch (ExecutionException ex) {
                    status.setText(ex.getCause().getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }.execute();
    }

    private void selectContext(boolean confirmed) {
        int token = ++request;
        rows.setRowCount(0);
        selectionChanged();
        var selected = context();
        refresh.setText("Refresh");
        refresh.setEnabled(true);
        if (selected == null) {
            status.setText("Select a Docker context or refresh the list.");
            return;
        }
        if (!selected.local() && !confirmed) {
            refresh.setText("Connect");
            status.setText("Select Connect to list containers in this remote context.");
            return;
        }
        refresh.setEnabled(false);
        status.setText("Listing running containers…");
        new SwingWorker<List<DockerBookmark.Container>, Void>() {
            protected List<DockerBookmark.Container> doInBackground() throws Exception {
                return DockerBookmark.running(cli, selected.name());
            }

            protected void done() {
                if (token != request) return;
                refresh.setEnabled(true);
                try {
                    containers = get();
                    for (var c : containers) rows.addRow(new Object[] {c.name, c.project, c.service, c.image, c.state});
                    filter();
                    status.setText(
                            containers.isEmpty()
                                    ? "No running containers. Start one and refresh."
                                    : "Open the last 250 lines and follow new events. Stop leaves the container running.");
                } catch (ExecutionException ex) {
                    status.setText(ex.getCause().getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }.execute();
    }
}
