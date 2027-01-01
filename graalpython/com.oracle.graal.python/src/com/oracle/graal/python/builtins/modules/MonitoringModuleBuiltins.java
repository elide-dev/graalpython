/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.oracle.graal.python.builtins.modules;

import static com.oracle.graal.python.util.PythonUtils.toInternedTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.ArgumentClinic.ClinicConversion;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.namespace.PSimpleNamespace;
import com.oracle.graal.python.builtins.objects.object.PythonObject;
import com.oracle.graal.python.lib.PyLongAsLongNode;
import com.oracle.graal.python.lib.PyNumberIndexNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.SysMonitoringState;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendsModule = "sys.monitoring")
public final class MonitoringModuleBuiltins extends PythonBuiltins {
    public static final TruffleString T_SYS_MONITORING = tsLiteral("sys.monitoring");
    public static final TruffleString T_MONITORING = tsLiteral("monitoring");
    private static final TruffleString T_DISABLE = tsLiteral("DISABLE");
    private static final TruffleString T_MISSING = tsLiteral("MISSING");

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return MonitoringModuleBuiltinsFactory.getFactories();
    }

    @Override
    public void initialize(Python3Core core) {
        PythonLanguage language = core.getLanguage();
        addBuiltinConstant("DEBUGGER_ID", SysMonitoringState.DEBUGGER_ID);
        addBuiltinConstant("COVERAGE_ID", SysMonitoringState.COVERAGE_ID);
        addBuiltinConstant("PROFILER_ID", SysMonitoringState.PROFILER_ID);
        addBuiltinConstant("OPTIMIZER_ID", SysMonitoringState.OPTIMIZER_ID);

        PythonObject disableObj = PFactory.createPythonObject(PythonBuiltinClassType.PythonObject, PythonBuiltinClassType.PythonObject.getInstanceShape(language));
        PythonObject missingObj = PFactory.createPythonObject(PythonBuiltinClassType.PythonObject, PythonBuiltinClassType.PythonObject.getInstanceShape(language));
        addBuiltinConstant("DISABLE", disableObj);
        addBuiltinConstant("MISSING", missingObj);
        core.getContext().getMonitoringState().setSentinels(disableObj, missingObj);

        PSimpleNamespace eventsNs = PFactory.createSimpleNamespace(language);
        eventsNs.setAttribute(toInternedTruffleStringUncached("NO_EVENTS"), 0);
        for (int i = 0; i < SysMonitoringState.NUM_EVENTS; i++) {
            eventsNs.setAttribute(toInternedTruffleStringUncached(SysMonitoringState.EVENT_NAMES[i]), 1 << i);
        }
        addBuiltinConstant("events", eventsNs);

        super.initialize(core);

        PythonModule monitoringModule = PFactory.createPythonModule(T_SYS_MONITORING);
        core.addBuiltinsTo(monitoringModule, this);
        core.getSysModule().setAttribute(T_MONITORING, monitoringModule);
    }

    @Override
    public boolean hasPatchPostInitialize() {
        return true;
    }

    @Override
    public void patchPostInitialize(Python3Core core) {
        Object monitoringObj = core.getSysModule().getAttribute(T_MONITORING);
        if (monitoringObj instanceof PythonModule mod) {
            core.getContext().getMonitoringState().setSentinels(mod.getAttribute(T_DISABLE), mod.getAttribute(T_MISSING));
        }
    }

    @Builtin(name = "use_tool_id", minNumOfPositionalArgs = 2, parameterNames = {"tool_id", "name"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @ArgumentClinic(name = "name", conversion = ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class UseToolIdNode extends PythonBinaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.UseToolIdNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static PNone doIt(int toolId, TruffleString name,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            context.getMonitoringState().useToolId(inliningTarget, toolId, name);
            return PNone.NONE;
        }
    }

    @Builtin(name = "clear_tool_id", minNumOfPositionalArgs = 1, parameterNames = {"tool_id"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class ClearToolIdNode extends PythonUnaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.ClearToolIdNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static PNone doIt(int toolId,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            context.getMonitoringState().clearToolId(inliningTarget, context, toolId);
            return PNone.NONE;
        }
    }

    @Builtin(name = "free_tool_id", minNumOfPositionalArgs = 1, parameterNames = {"tool_id"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class FreeToolIdNode extends PythonUnaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.FreeToolIdNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static PNone doIt(int toolId,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            context.getMonitoringState().freeToolId(inliningTarget, context, toolId);
            return PNone.NONE;
        }
    }

    @Builtin(name = "get_tool", minNumOfPositionalArgs = 1, parameterNames = {"tool_id"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class GetToolNode extends PythonUnaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.GetToolNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object doIt(int toolId,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            return context.getMonitoringState().getTool(inliningTarget, toolId);
        }
    }

    @Builtin(name = "register_callback", minNumOfPositionalArgs = 3, parameterNames = {"tool_id", "event", "func"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @ArgumentClinic(name = "event", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class RegisterCallbackNode extends PythonTernaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.RegisterCallbackNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object doIt(int toolId, int event, Object func,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            return context.getMonitoringState().registerCallback(inliningTarget, context, toolId, event, func);
        }
    }

    @Builtin(name = "get_events", minNumOfPositionalArgs = 1, parameterNames = {"tool_id"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class GetEventsNode extends PythonUnaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.GetEventsNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static int doIt(int toolId,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            return context.getMonitoringState().getEvents(inliningTarget, toolId);
        }
    }

    @Builtin(name = "set_events", minNumOfPositionalArgs = 2, parameterNames = {"tool_id", "event_set"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class SetEventsNode extends PythonBinaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.SetEventsNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static PNone doIt(VirtualFrame frame, int toolId, Object eventSetObj,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyNumberIndexNode indexNode,
                        @Cached PyLongAsLongNode asLongNode) {
            long eventSet = asLongNode.execute(frame, inliningTarget, indexNode.execute(frame, inliningTarget, eventSetObj));
            context.getMonitoringState().setEvents(inliningTarget, context, toolId, eventSet);
            return PNone.NONE;
        }
    }

    @Builtin(name = "get_local_events", minNumOfPositionalArgs = 2, parameterNames = {"tool_id", "code"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class GetLocalEventsNode extends PythonBinaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.GetLocalEventsNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static int doIt(int toolId, Object code,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context) {
            return context.getMonitoringState().getLocalEvents(inliningTarget, toolId, code);
        }
    }

    @Builtin(name = "set_local_events", minNumOfPositionalArgs = 3, parameterNames = {"tool_id", "code", "event_set"})
    @ArgumentClinic(name = "tool_id", conversion = ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class SetLocalEventsNode extends PythonTernaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MonitoringModuleBuiltinsClinicProviders.SetLocalEventsNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static PNone doIt(VirtualFrame frame, int toolId, Object code, Object eventSetObj,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyNumberIndexNode indexNode,
                        @Cached PyLongAsLongNode asLongNode) {
            long eventSet = asLongNode.execute(frame, inliningTarget, indexNode.execute(frame, inliningTarget, eventSetObj));
            context.getMonitoringState().setLocalEvents(inliningTarget, context, toolId, code, eventSet);
            return PNone.NONE;
        }
    }

    @Builtin(name = "restart_events")
    @GenerateNodeFactory
    abstract static class RestartEventsNode extends PythonBuiltinNode {
        @Specialization
        static PNone doIt(@Bind PythonContext context) {
            context.getMonitoringState().restartEvents();
            return PNone.NONE;
        }
    }

    @Builtin(name = "_all_events")
    @GenerateNodeFactory
    abstract static class AllEventsNode extends PythonBuiltinNode {
        @Specialization
        static Object doIt(@Bind PythonContext context,
                        @Bind PythonLanguage language) {
            return context.getMonitoringState().allEvents(language);
        }
    }
}
