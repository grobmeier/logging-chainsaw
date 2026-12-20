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

import javax.swing.SwingUtilities;
import org.junit.Test;

public class LayoutPreviewTest {
    @Test
    public void changingAnyInputRequiresAnotherPreview() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LayoutPreview panel = new LayoutPreview();
            assertNull(panel.approvedLayout());
            panel.samples.setText("12:34:56.789 [main] INFO  orders.Api - started\nunmatched");
            panel.preview();
            assertNotNull(panel.approvedLayout());
            assertEquals(2, panel.results.getRowCount());
            assertEquals("unmatched", panel.results.getValueAt(1, 0));
            assertEquals("Raw line", panel.results.getValueAt(1, 1));
            panel.dialect.setSelectedIndex(1);
            assertNull(panel.approvedLayout());
            panel.preview();
            assertNotNull(panel.approvedLayout());
            panel.pattern.setText("%logger{4} %msg");
            assertNull(panel.approvedLayout());
            panel.preview();
            assertNull(panel.approvedLayout());
            panel.pattern.setText("%d{HH:mm:ss.SSS} [%thread] %-5level %logger - %msg%n");
            panel.preview();
            panel.samples.setText("invalid");
            assertNull(panel.approvedLayout());
            panel.preview();
            assertNull(panel.approvedLayout());
        });
    }
}
