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

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import org.apache.log4j.chainsaw.layout.DefaultLayoutFactory;
import org.apache.log4j.chainsaw.layout.EventDetailLayout;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEventBuilder;
import org.apache.log4j.chainsaw.logevents.Level;
import org.junit.Test;

public class DetailViewTest {
    @Test
    public void switchesViewsAndCopiesOnlyTheCurrentTrace() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var pane = new JEditorPane();
            var toolbar = new JToolBar();
            var layout = new EventDetailLayout();
            layout.setConversionPattern(DefaultLayoutFactory.getDefaultPatternLayout());
            var copied = new AtomicReference<String>();
            var view = new DetailView(pane, toolbar, layout, copied::set);
            var builder = new ChainsawLoggingEventBuilder()
                    .setLogger("orders")
                    .setTimestamp(Instant.now())
                    .setLevel(Level.ERROR);
            String trace = "java.io.IOException: <closed>\n\tat app.Run.main(Run.java:1)";
            String raw = "ERROR app - Failed\n" + trace;
            var failure = builder.setMessage(raw, 12).create();
            view.showEvent(failure);
            button(toolbar, "Stack trace").doClick(0);
            assertEquals(trace, pane.getText());
            pane.select(0, 7);
            view.showEvent(failure);
            assertEquals("java.io", pane.getSelectedText());
            button(toolbar, "Copy trace").doClick(0);
            assertEquals(trace, copied.get());
            button(toolbar, "Original").doClick(0);
            assertEquals(raw, pane.getText());
            view.showEvent(builder.setMessage("Healthy").create());
            assertTrue(pane.getText().contains("Healthy"));
            assertFalse(button(toolbar, "Copy trace").isEnabled());
            assertFalse(button(toolbar, "Stack trace").isEnabled());
            view.showEvent(null);
            assertFalse(button(toolbar, "Original").isEnabled());
            assertFalse(pane.getText().contains("Healthy"));
        });
    }

    private AbstractButton button(JToolBar toolbar, String label) {
        for (var c : toolbar.getComponents()) {
            if (c instanceof AbstractButton && label.equals(((AbstractButton) c).getText())) return (AbstractButton) c;
        }
        throw new AssertionError(label);
    }
}
