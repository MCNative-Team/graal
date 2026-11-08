/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.svm.core.g1;

import org.graalvm.collections.EconomicMap;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateOptions.GCGroup;
import com.oracle.svm.core.option.GCOptionValue;
import com.oracle.svm.shared.option.APIOption;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.LayerVerifiedOption;
import com.oracle.svm.shared.option.LayerVerifiedOption.Kind;
import com.oracle.svm.shared.option.LayerVerifiedOption.Severity;
import com.oracle.svm.shared.option.ReplacingLocatableMultiOptionValue;

import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;

public class G1GCSelectionOptions {
    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @APIOption(name = "G1", group = GCGroup.class, customHelp = "G1 garbage collector")//
    @Option(help = "Use the G1 GC", deprecated = true, deprecationMessage = "Please use '--gc=G1' instead")//
    public static final HostedOptionKey<Boolean> UseG1GC = new HostedOptionKey<>(false) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
            if (newValue) {
                SubstrateOptions.SupportedGCs.update(values, ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter(GCOptionValue.G1.getValue()));
            } else if (values.containsKey(SubstrateOptions.SupportedGCs) &&
                            ((ReplacingLocatableMultiOptionValue.DelimitedString) values.get(SubstrateOptions.SupportedGCs)).contains(GCOptionValue.G1.getValue())) {
                SubstrateOptions.SupportedGCs.update(values, ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter());
            }
        }
    };
}
