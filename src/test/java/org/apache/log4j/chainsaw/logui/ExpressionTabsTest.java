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
package org.apache.log4j.chainsaw.logui;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEventBuilder;
import org.apache.log4j.rule.ExpressionRule;
import org.junit.Test;

public class ExpressionTabsTest {
    @Test
    public void liveBatchesReachEachMatchingTabOnceInSourceOrder() {
        ExpressionTabs tabs = new ExpressionTabs();
        List<ChainsawLoggingEvent> warnings = new ArrayList<>();
        List<ChainsawLoggingEvent> errors = new ArrayList<>();
        tabs.add(ExpressionRule.getRule("LEVEL >= WARN"), warnings::addAll);
        tabs.add(ExpressionRule.getRule("LEVEL >= ERROR"), errors::addAll);

        ChainsawLoggingEvent warn = event("WARN");
        ChainsawLoggingEvent error = event("ERROR");
        tabs.receiveChainsawEventBatch(List.of(warn, event("INFO"), error));
        tabs.receiveChainsawEventBatch(List.of(event("INFO")));

        assertEquals(List.of(warn, error), warnings);
        assertEquals(List.of(error), errors);
    }

    private static ChainsawLoggingEvent event(String level) {
        return new ChainsawLoggingEventBuilder()
                .setLevelFromString(level)
                .setMessage(level)
                .create();
    }
}
