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
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import javax.swing.*;
import org.apache.log4j.chainsaw.icons.ChainsawIcons;
import org.apache.log4j.chainsaw.logui.LogUI;
import org.apache.log4j.chainsaw.osx.OSXIntegration;
import org.apache.log4j.chainsaw.source.JavaLayout;

/**
 * The complete File Menu for the main GUI, containing
 * the Load, Save, Close Welcome Tab, and Exit actions
 *
 * @author Paul Smith &lt;psmith@apache.org&gt;
 * @author Scott Deboy &lt;sdeboy@apache.org&gt;
 */
public class FileMenu extends JMenu {
    final Action snapshot;
    final Action ssh;
    final Action docker;
    private final Action exitAction;
    private final Action loadLog4JAction;
    private final Action stopAction;
    private final Action reconnectAction;
    private final Action saveAction;

    public FileMenu(final LogUI logUI, Runnable openDockerLogs) {
        super("File");
        setMnemonic(KeyEvent.VK_F);

        loadLog4JAction = new AbstractAction("Open and Follow…", new ImageIcon(ChainsawIcons.FILE_OPEN)) {
            public void actionPerformed(ActionEvent e) {
                chooseFile(logUI, true, new JFileChooser());
            }
        };
        loadLog4JAction.putValue(
                Action.ACCELERATOR_KEY,
                KeyStroke.getKeyStroke(
                        KeyEvent.VK_O, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()));
        loadLog4JAction.putValue(Action.SHORT_DESCRIPTION, "Open a text log and follow new lines");
        stopAction = new AbstractAction("Stop Reading", new ImageIcon(ChainsawIcons.ICON_STOP)) {
            public void actionPerformed(ActionEvent e) {
                logUI.stopReading();
            }
        };
        stopAction.putValue(Action.SHORT_DESCRIPTION, "Stop reading the current log and keep its events");
        stopAction.putValue(
                Action.ACCELERATOR_KEY,
                KeyStroke.getKeyStroke(
                        KeyEvent.VK_PERIOD, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()));
        stopAction.setEnabled(false);

        saveAction = new FileSaveAction(logUI);
        saveAction.setEnabled(false);

        exitAction = new AbstractAction() {
            public void actionPerformed(ActionEvent e) {
                logUI.exit();
            }
        };

        exitAction.putValue(
                Action.ACCELERATOR_KEY,
                KeyStroke.getKeyStroke(
                        KeyEvent.VK_X, Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
        exitAction.putValue(Action.SHORT_DESCRIPTION, "Exits the Application");
        exitAction.putValue(Action.MNEMONIC_KEY, KeyEvent.VK_X);
        exitAction.putValue(Action.NAME, "Exit");

        JMenuItem menuItemExit = new JMenuItem(exitAction);

        add(loadLog4JAction);
        snapshot = new AbstractAction("Open Snapshot…") {
            public void actionPerformed(ActionEvent e) {
                chooseFile(logUI, false, new JFileChooser());
            }
        };
        add(snapshot);
        add(new AbstractAction("Browse Large Log…") {
            public void actionPerformed(ActionEvent e) {
                var chooser = new JFileChooser();
                if (chooser.showOpenDialog(logUI) == JFileChooser.APPROVE_OPTION) {
                    new LazyLogWindow(logUI, chooser.getSelectedFile().toPath()).setVisible(true);
                }
            }
        });
        ssh = new AbstractAction("Stream over SSH…") {
            public void actionPerformed(ActionEvent e) {
                openSshDialog(logUI, null);
            }
        };
        add(ssh);
        docker = new AbstractAction("Open Docker logs…") {
            public void actionPerformed(ActionEvent e) {
                openDockerLogs.run();
            }
        };
        add(docker);
        add(new AbstractAction("Open with Java Layout…") {
            public void actionPerformed(ActionEvent e) {
                openWithLayout(logUI);
            }
        });
        add(new AbstractAction("Use Automatic Detection for New Lines") {
            public void actionPerformed(ActionEvent e) {
                var panel = logUI.getCurrentLogPanel();
                if (panel != null && panel.getLogSource() != null) {
                    panel.getLogSource().setLayout(null);
                }
            }
        });
        reconnectAction = new AbstractAction("Reconnect Journal") {
            public void actionPerformed(ActionEvent event) {
                logUI.reconnectJournal();
            }
        };
        reconnectAction.setEnabled(false);
        add(reconnectAction);
        add(stopAction);
        add(saveAction);
        addSeparator();

        var recent = new JMenu("Recently opened");
        logUI.recentFiles().onChange(() -> buildMRUMenu(recent, logUI));
        buildMRUMenu(recent, logUI);
        add(recent);
        if (!OSXIntegration.IS_OSX) {
            addSeparator();
            add(menuItemExit);
        }
    }

    static void chooseFile(LogUI logUI, boolean follow, JFileChooser chooser) {
        chooser.setDialogTitle(follow ? "Open and follow a text log" : "Open a text, XML or ZIP snapshot");
        if (chooser.showOpenDialog(logUI) == JFileChooser.APPROVE_OPTION) {
            logUI.openLogFile(chooser.getSelectedFile(), follow);
        }
    }

    private void openWithLayout(LogUI logUI) {
        LayoutPreview panel = new LayoutPreview();
        String[] actions = {"Open File…", "Follow File…", "Stream over SSH…", "Cancel"};
        while (true) {
            int choice = JOptionPane.showOptionDialog(
                    logUI,
                    panel,
                    "Preview Java Layout",
                    JOptionPane.DEFAULT_OPTION,
                    JOptionPane.PLAIN_MESSAGE,
                    null,
                    actions,
                    actions[3]);
            if (choice < 0 || choice == 3) return;
            JavaLayout layout = panel.approvedLayout();
            if (!panel.hasApproval()) {
                JOptionPane.showMessageDialog(logUI, "Preview a matching sample first.");
                continue;
            }
            if (choice == 2) {
                openSshDialog(logUI, layout);
                return;
            }
            JFileChooser chooser = new JFileChooser();
            if (chooser.showOpenDialog(logUI) != JFileChooser.APPROVE_OPTION) return;
            try {
                logUI.openLogFile(chooser.getSelectedFile(), choice == 1, layout);
                return;
            } catch (IllegalArgumentException invalid) {
                JOptionPane.showMessageDialog(logUI, invalid.getMessage());
            }
        }
    }

    private void openSshDialog(LogUI logUI, JavaLayout layout) {
        JTextField host = new JTextField(32);
        JTextField command = new JTextField("journalctl -f --no-pager");
        File[] identity = new File[1];
        JLabel selected = new JLabel("SSH defaults");
        JButton clear = new JButton("Clear");
        clear.addActionListener(event -> {
            identity[0] = null;
            selected.setText("SSH defaults");
        });
        JButton browse = new JButton("Browse…");
        browse.addActionListener(event -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Select SSH identity file");
            if (chooser.showOpenDialog(logUI) == JFileChooser.APPROVE_OPTION) {
                identity[0] = chooser.getSelectedFile();
                selected.setText(identity[0].getName());
            }
        });
        JPanel identityPanel = new JPanel(new BorderLayout(6, 0));
        identityPanel.add(selected, BorderLayout.CENTER);
        identityPanel.add(clear, BorderLayout.WEST);
        identityPanel.add(browse, BorderLayout.EAST);
        Object[] fields = {
            "SSH host or alias",
            host,
            "SSH identity file (optional)",
            identityPanel,
            "Command to run on the remote host",
            command,
            "Use a known host and a key that needs no prompt.",
            "Only run commands you trust. Do not enter passwords."
        };
        while (JOptionPane.showOptionDialog(
                        logUI,
                        fields,
                        "Stream over SSH",
                        JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.PLAIN_MESSAGE,
                        null,
                        new String[] {"Run on Host", "Cancel"},
                        "Run on Host")
                == JOptionPane.OK_OPTION) {
            try {
                logUI.streamSsh(host.getText().trim(), command.getText(), identity[0], null, layout);
                return;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(logUI, ex.getMessage(), "SSH", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private void buildMRUMenu(JMenu menu, LogUI ui) {
        menu.removeAll();
        for (var entry : ui.recentFiles().entries()) {
            var item = menu.add(entry.file().getPath());
            item.addActionListener(e -> ui.openLogFile(entry.file(), entry.follow()));
        }
        menu.setEnabled(menu.getItemCount() > 0);
    }

    public JPopupMenu sourceMenu() {
        var menu = new JPopupMenu();
        menu.add(loadLog4JAction);
        menu.add(snapshot);
        menu.addSeparator();
        menu.add(docker);
        menu.add(ssh);
        return menu;
    }

    public Action getLog4JFileOpenAction() {
        return loadLog4JAction;
    }

    public Action getReconnectAction() {
        return reconnectAction;
    }

    public Action getStopAction() {
        return stopAction;
    }

    public Action getFileSaveAction() {
        return saveAction;
    }

    Action getExitAction() {
        return exitAction;
    }
}
