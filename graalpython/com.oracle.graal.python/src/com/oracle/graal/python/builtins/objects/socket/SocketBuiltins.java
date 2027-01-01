/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.objects.socket;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.MemoryError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.OSError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.builtins.objects.exception.OSErrorEnum.EBADF;
import static com.oracle.graal.python.builtins.objects.exception.OSErrorEnum.EINPROGRESS;
import static com.oracle.graal.python.builtins.objects.exception.OSErrorEnum.EWOULDBLOCK;
import static com.oracle.graal.python.builtins.objects.exception.OSErrorEnum.EINTR;
import static com.oracle.graal.python.builtins.objects.exception.OSErrorEnum.EISCONN;
import static com.oracle.graal.python.builtins.objects.exception.OSErrorEnum.ENOTSOCK;
import static com.oracle.graal.python.builtins.objects.socket.PSocket.INVALID_FD;
import static com.oracle.graal.python.nodes.BuiltinNames.T__SOCKET;
import static com.oracle.graal.python.runtime.PosixConstants.SOL_SOCKET;
import static com.oracle.graal.python.runtime.PosixConstants.SO_ERROR;
import static com.oracle.graal.python.runtime.PosixConstants.SO_PROTOCOL;
import static com.oracle.graal.python.runtime.PosixConstants.SO_TYPE;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.ArrayList;
import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.PythonOS;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.annotations.Slot.SlotSignature;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.modules.SocketModuleBuiltins;
import com.oracle.graal.python.builtins.modules.SysModuleBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.buffer.PythonBufferAccessLibrary;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.exception.OSErrorEnum;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.socket.SocketUtils.TimeoutHelper;
import com.oracle.graal.python.builtins.objects.str.StringUtils.SimpleTruffleStringFormatNode;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.TypeNodes;
import com.oracle.graal.python.lib.IteratorExhausted;
import com.oracle.graal.python.lib.PyBufferRelease;
import com.oracle.graal.python.lib.PyIterNextNode;
import com.oracle.graal.python.lib.PyLongAsIntNode;
import com.oracle.graal.python.lib.PyNumberIndexNode;
import com.oracle.graal.python.lib.PyObjectGetBuffer;
import com.oracle.graal.python.lib.PyObjectGetIter;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PConstructAndRaiseNode;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.builtins.TupleNodes.GetTupleStorage;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonQuaternaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonVarargsBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.runtime.ExecutionContext.BoundaryCallContext;
import com.oracle.graal.python.runtime.GilNode;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PosixConstants;
import com.oracle.graal.python.runtime.PosixSupport;
import com.oracle.graal.python.runtime.PosixSupport.CmsgItem;
import com.oracle.graal.python.runtime.PosixSupport.PosixErrnoException;
import com.oracle.graal.python.runtime.PosixSupport.PosixException;
import com.oracle.graal.python.runtime.PosixSupport.RecvfromResult;
import com.oracle.graal.python.runtime.PosixSupport.RecvmsgResult;
import com.oracle.graal.python.runtime.PosixSupport.UniversalSockAddr;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.SequenceStorage;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.graal.python.util.TimeUtils;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.PSocket)
public final class SocketBuiltins extends PythonBuiltins {

    public static final TpSlots SLOTS = SocketBuiltinsSlotsGen.SLOTS;
    private static final TruffleString T_SOCKET_NEW = tsLiteral("socket.__new__");
    private static final TruffleString T_SOCKET_BIND = tsLiteral("socket.bind");
    private static final TruffleString T_SOCKET_CONNECT = tsLiteral("socket.connect");
    private static final TruffleString T_SOCKET_SENDTO = tsLiteral("socket.sendto");
    private static final TruffleString T_SOCKET_SENDMSG = tsLiteral("socket.sendmsg");

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return SocketBuiltinsFactory.getFactories();
    }

    private static void checkSelectable(Node inliningTarget, PRaiseNode raiseNode, PSocket socket) {
        if (!isSelectable(socket)) {
            throw raiseNode.raise(inliningTarget, OSError, ErrorMessages.UNABLE_TO_SELECT_ON_SOCKET);
        }
    }

    private static boolean isSelectable(PSocket socket) {
        // See posix.c - on Unix systems we use poll() instead of select() which does not have the
        // limitation of select()
        return PythonLanguage.getPythonOS() != PythonOS.PLATFORM_WIN32 || socket.getTimeoutNs() <= 0 || socket.getFd() < PosixConstants.FD_SETSIZE.value;
    }

    // socket(family=AF_INET, type=SOCK_STREAM, proto=0, fileno=None)
    @Slot(value = SlotKind.tp_new, isComplex = true)
    @SlotSignature(name = "socket", minNumOfPositionalArgs = 1, takesVarArgs = true, takesVarKeywordArgs = true)
    @GenerateNodeFactory
    public abstract static class SocketNode extends PythonVarargsBuiltinNode {
        // All the "real" work is done by __init__
        @Specialization
        Object socket(Object cls,
                        @Cached TypeNodes.GetInstanceShape getInstanceShape) {
            return PFactory.createSocket(cls, getInstanceShape.execute(cls));
        }
    }

    @Slot(value = SlotKind.tp_init, isComplex = true)
    @SlotSignature(name = "socket", minNumOfPositionalArgs = 1, parameterNames = {"$self", "family", "type", "proto", "fileno"})
    @ArgumentClinic(name = "family", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "-1")
    @ArgumentClinic(name = "type", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "-1")
    @ArgumentClinic(name = "proto", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "-1")
    @GenerateNodeFactory
    public abstract static class InitNode extends PythonClinicBuiltinNode {
        @Specialization
        static Object init(VirtualFrame frame, PSocket self, int familyIn, int typeIn, int protoIn, @SuppressWarnings("unused") PNone fileno,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Exclusive @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached GilNode gil,
                        @Exclusive @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            // sic! CPython really has __new__ there, even though it's in __init__
            auditNode.audit(frame, inliningTarget, T_SOCKET_NEW, self, familyIn, typeIn, protoIn);
            int family = familyIn;
            if (family == -1) {
                family = PosixConstants.AF_INET.value;
            }
            int type = typeIn;
            if (type == -1) {
                type = PosixConstants.SOCK_STREAM.value;
            }
            int proto = protoIn;
            if (proto == -1) {
                proto = 0;
            }
            try {
                // TODO SOCK_CLOEXEC?
                int fd;
                gil.release(true);
                try {
                    fd = context.getPosixSupport().socket(family, type, proto);
                } finally {
                    gil.acquire();
                }
                try {
                    context.getPosixSupport().setInheritable(fd, false);
                    sockInit(context, self, fd, family, type, proto);
                } catch (Exception e) {
                    // If we failed before giving the fd to python-land, close it
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    try {
                        context.getPosixSupport().close(fd);
                    } catch (PosixException posixException) {
                        // ignore
                    }
                    throw e;
                }
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        @Specialization(guards = "!isPNone(fileno)")
        static Object init(VirtualFrame frame, PSocket self, int familyIn, int typeIn, int protoIn, Object fileno,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Exclusive @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached PyLongAsIntNode asIntNode,
                        @Exclusive @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            // sic! CPython really has __new__ there, even though it's in __init__
            auditNode.audit(frame, inliningTarget, T_SOCKET_NEW, self, familyIn, typeIn, protoIn);

            int fd = asIntNode.execute(frame, inliningTarget, fileno);
            if (fd < 0) {
                throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEG_FILE_DESC);
            }
            int family = familyIn;
            try {
                UniversalSockAddr addr = context.getPosixSupport().getsockname(fd);
                if (family == -1) {
                    family = addr.getFamily();
                }
            } catch (PosixException e) {
                if (family == -1 || e.hasErrno(EBADF) || e.hasErrno(ENOTSOCK)) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            }
            try {
                int type = typeIn;
                if (type == -1) {
                    type = getIntSockopt(context.getPosixSupport(), fd, SOL_SOCKET.value, SO_TYPE.value);
                }
                int proto = protoIn;
                if (SO_PROTOCOL.defined) {
                    if (proto == -1) {
                        proto = getIntSockopt(context.getPosixSupport(), fd, SOL_SOCKET.value, SO_PROTOCOL.getValueIfDefined());
                    }
                } else {
                    proto = 0;
                }
                sockInit(context, self, fd, family, type, proto);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        private static void sockInit(PythonContext context,
                        PSocket self, int fd, int family, int type, int proto) throws PosixException {
            self.setFd(fd);
            self.setFamily(family);
            int cleanType = type;
            boolean sockNonBlock = false;
            if (PosixConstants.SOCK_CLOEXEC.defined) {
                cleanType &= ~PosixConstants.SOCK_CLOEXEC.getValueIfDefined();
            }
            if (PosixConstants.SOCK_NONBLOCK.defined && (cleanType & PosixConstants.SOCK_NONBLOCK.getValueIfDefined()) != 0) {
                cleanType &= ~PosixConstants.SOCK_NONBLOCK.getValueIfDefined();
                sockNonBlock = true;
            }
            self.setType(cleanType);
            self.setProto(proto);
            long defaultTimeout = sockNonBlock ? 0L : context.lookupBuiltinModule(T__SOCKET).getModuleState(Long.class);
            self.setTimeoutNs(defaultTimeout);
            if (defaultTimeout >= 0) {
                context.getPosixSupport().setBlocking(fd, false);
            }
        }

        private static int getIntSockopt(PosixSupport posixSupport, int fd, int level, int option) throws PosixException {
            byte[] tmp = new byte[4];
            int len = posixSupport.getsockopt(fd, level, option, tmp, tmp.length);
            assert len == tmp.length;
            return PythonUtils.ARRAY_ACCESSOR.getInt(tmp, 0);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.InitNodeClinicProviderGen.INSTANCE;
        }
    }

    @Slot(value = SlotKind.tp_repr, isComplex = true)
    @GenerateNodeFactory
    abstract static class ReprNode extends PythonUnaryBuiltinNode {
        @Specialization
        TruffleString repr(PSocket self,
                        @Cached SimpleTruffleStringFormatNode simpleTruffleStringFormatNode) {
            return simpleTruffleStringFormatNode.format("<socket object, fd=%d, family=%d, type=%d, proto=%d>", self.getFd(), self.getFamily(), self.getType(), self.getProto());
        }
    }

    // accept()
    @Builtin(name = "_accept", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class AcceptNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object accept(VirtualFrame frame, PSocket self,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            checkSelectable(inliningTarget, raiseNode, self);

            try {
                PosixSupport posixSupport = context.getPosixSupport();
                PosixSupport.AcceptResult acceptResult = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, posixSupport, gil, self,
                                s -> s.accept(self.getFd()),
                                false, false);
                try {
                    Object pythonAddr = makeSockAddrNode.execute(frame, inliningTarget, acceptResult.sockAddr);
                    posixSupport.setInheritable(acceptResult.socketFd, false);
                    return PFactory.createTuple(context.getLanguage(inliningTarget), new Object[]{acceptResult.socketFd, pythonAddr});
                } catch (Exception e) {
                    // If we failed before giving the fd to python-land, close it
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    try {
                        posixSupport.close(acceptResult.socketFd);
                    } catch (PosixException posixException) {
                        // ignore
                    }
                    throw e;
                }
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }
    }

    // bind(address)
    @Builtin(name = "bind", minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class BindNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object bind(VirtualFrame frame, PSocket self, Object address,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached SocketNodes.GetSockAddrArgNode getSockAddrArgNode,
                        @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            UniversalSockAddr addr = getSockAddrArgNode.execute(frame, self, address, "bind");
            auditNode.audit(frame, inliningTarget, T_SOCKET_BIND, self, address);

            try {
                gil.release(true);
                try {
                    context.getPosixSupport().bind(self.getFd(), addr);
                } finally {
                    gil.acquire();
                }
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }
    }

    // close()
    @Builtin(name = "close", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class CloseNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object close(VirtualFrame frame, PSocket socket,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            int fd = socket.getFd();
            if (fd != INVALID_FD) {
                try {
                    socket.setFd(INVALID_FD);
                    gil.release(true);
                    try {
                        context.getPosixSupport().close(fd);
                    } finally {
                        gil.acquire();
                    }
                } catch (PosixException e) {
                    // CPython ignores ECONNRESET on close
                    if (!e.hasErrno(OSErrorEnum.ECONNRESET)) {
                        throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                    }
                }
            }
            return PNone.NONE;
        }
    }

    // connect(address)
    @Builtin(name = "connect", minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class ConnectNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object connect(VirtualFrame frame, PSocket self, Object address,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Cached SocketNodes.GetSockAddrArgNode getSockAddrArgNode,
                        @Cached GilNode gil,
                        @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            UniversalSockAddr connectAddr = getSockAddrArgNode.execute(frame, self, address, "connect");

            auditNode.audit(frame, inliningTarget, T_SOCKET_CONNECT, self, address);

            try {
                doConnect(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, self, connectAddr);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        static void doConnect(Frame frame, Node inliningTarget, PConstructAndRaiseNode.Lazy constructAndRaiseNode, PosixSupport posixSupport, GilNode gil, PSocket self,
                        UniversalSockAddr connectAddr) throws PosixException {
            try {
                gil.release(true);
                try {
                    posixSupport.connect(self.getFd(), connectAddr);
                } finally {
                    gil.acquire();
                }
            } catch (PosixException e) {
                boolean waitConnect;
                if (e.hasErrno(EINTR)) {
                    PythonContext.triggerAsyncActions(constructAndRaiseNode);
                    waitConnect = self.getTimeoutNs() != 0 && isSelectable(self);
                } else {
                    // Winsock reports WSAEWOULDBLOCK for a nonblocking connection in progress.
                    boolean inProgress = e.hasErrno(EINPROGRESS) ||
                                    (PythonLanguage.getPythonOS() == PythonOS.PLATFORM_WIN32 && e.hasErrno(EWOULDBLOCK));
                    waitConnect = self.getTimeoutNs() > 0 && inProgress && isSelectable(self);
                }
                if (waitConnect) {
                    SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, posixSupport, gil, self,
                                    s -> {
                                        byte[] tmp = new byte[4];
                                        s.getsockopt(self.getFd(), SOL_SOCKET.value, SO_ERROR.value, tmp, tmp.length);
                                        int err = PythonUtils.ARRAY_ACCESSOR.getInt(tmp, 0);
                                        if (err != 0 && err != EISCONN.getNumber()) {
                                            throw new PosixErrnoException(err, PosixConstants.IS_WIN32 ? s.winerror(err) : s.strerror(err), PosixConstants.IS_WIN32 ? err : null);
                                        }
                                        return null;
                                    },
                                    true, true);
                } else {
                    throw e;
                }
            }
        }
    }

    // connect_ex(address)
    @Builtin(name = "connect_ex", minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class ConnectExNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object connectEx(VirtualFrame frame, PSocket self, Object address,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Cached SocketNodes.GetSockAddrArgNode getSockAddrArgNode,
                        @Cached GilNode gil,
                        @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            UniversalSockAddr connectAddr = getSockAddrArgNode.execute(frame, self, address, "connect_ex");

            auditNode.audit(frame, inliningTarget, T_SOCKET_CONNECT, self, address); // sic! connect

            try {
                ConnectNode.doConnect(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, self, connectAddr);
            } catch (PosixException e) {
                if (e instanceof PosixErrnoException errnoException) {
                    return errnoException.getErrorCode();
                }
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return 0;
        }
    }

    // getpeername()
    @Builtin(name = "getpeername", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class GetPeerNameNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object get(VirtualFrame frame, PSocket socket,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            try {
                UniversalSockAddr addr;
                gil.release(true);
                try {
                    addr = context.getPosixSupport().getpeername(socket.getFd());
                } finally {
                    gil.acquire();
                }
                return makeSockAddrNode.execute(frame, inliningTarget, addr);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }
    }

    // getsockname()
    @Builtin(name = "getsockname", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class GetSockNameNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object get(VirtualFrame frame, PSocket socket,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            try {
                UniversalSockAddr addr;
                gil.release(true);
                try {
                    addr = context.getPosixSupport().getsockname(socket.getFd());
                } finally {
                    gil.acquire();
                }
                return makeSockAddrNode.execute(frame, inliningTarget, addr);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }
    }

    // getblocking()
    @Builtin(name = "getblocking", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetBlockingNode extends PythonUnaryBuiltinNode {
        @Specialization
        static boolean get(PSocket socket) {
            return socket.getTimeoutNs() != 0;
        }
    }

    // gettimeout
    @Builtin(name = "gettimeout", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class GetTimeoutNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object get(PSocket socket) {
            if (socket.getTimeoutNs() < 0) {
                return PNone.NONE;
            } else {
                return TimeUtils.pyTimeAsSecondsDouble(socket.getTimeoutNs());
            }
        }
    }

    // listen
    @Builtin(name = "listen", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "backlog"})
    @ArgumentClinic(name = "backlog", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "128")
    @GenerateNodeFactory
    abstract static class ListenNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static Object listen(VirtualFrame frame, PSocket self, int backlogIn,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            int backlog = backlogIn;
            if (backlog < 0) {
                backlog = 0;
            }
            try {
                gil.release(true);
                try {
                    context.getPosixSupport().listen(self.getFd(), backlog);
                } finally {
                    gil.acquire();
                }
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.ListenNodeClinicProviderGen.INSTANCE;
        }
    }

    // recv(bufsize[, flags])
    @Builtin(name = "recv", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 3, parameterNames = {"$self", "nbytes", "flags"})
    @ArgumentClinic(name = "nbytes", conversion = ArgumentClinic.ClinicConversion.Index)
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class RecvNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        static Object recv(VirtualFrame frame, PSocket socket, int recvlen, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            if (recvlen < 0) {
                throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEG_BUFF_SIZE_IN_RECV);
            }
            checkSelectable(inliningTarget, raiseNode, socket);
            PythonLanguage language = context.getLanguage(inliningTarget);
            if (recvlen == 0) {
                return PFactory.createEmptyBytes(language);
            }

            byte[] bytes;
            try {
                bytes = new byte[recvlen];
            } catch (OutOfMemoryError error) {
                throw raiseNode.raise(inliningTarget, MemoryError);
            }

            try {
                int outlen = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                s -> s.recv(socket.getFd(), bytes, 0, bytes.length, flags),
                                false, false);
                if (outlen == 0) {
                    return PFactory.createEmptyBytes(language);
                }
                // TODO maybe resize if much smaller?
                return PFactory.createBytes(language, bytes, outlen);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.RecvNodeClinicProviderGen.INSTANCE;
        }
    }

    // recvfrom(bufsize[, flags])
    @Builtin(name = "recvfrom", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 3, parameterNames = {"$self", "nbytes", "flags"})
    @ArgumentClinic(name = "nbytes", conversion = ArgumentClinic.ClinicConversion.Index)
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class RecvFromNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        static Object recvFrom(VirtualFrame frame, PSocket socket, int recvlen, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached GilNode gil,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            if (recvlen < 0) {
                throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEG_BUFF_SIZE_IN_RECVFROM);
            }
            checkSelectable(inliningTarget, raiseNode, socket);

            byte[] bytes;
            try {
                bytes = new byte[recvlen];
            } catch (OutOfMemoryError error) {
                throw raiseNode.raise(inliningTarget, MemoryError);
            }

            try {
                RecvfromResult result = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                s -> s.recvfrom(socket.getFd(), bytes, 0, bytes.length, flags),
                                false, false);
                PBytes resultBytes;
                PythonLanguage language = context.getLanguage(inliningTarget);
                if (result.readBytes == 0) {
                    resultBytes = PFactory.createEmptyBytes(language);
                } else {
                    // TODO maybe resize if much smaller?
                    resultBytes = PFactory.createBytes(language, bytes, result.readBytes);
                }
                return PFactory.createTuple(language, new Object[]{resultBytes, makeSockAddrNode.execute(frame, inliningTarget, result.sockAddr)});
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.RecvFromNodeClinicProviderGen.INSTANCE;
        }
    }

    // recv_into(bufsize[, flags])
    @Builtin(name = "recv_into", minNumOfPositionalArgs = 2, parameterNames = {"$self", "buffer", "nbytes", "flags"})
    @ArgumentClinic(name = "nbytes", conversion = ArgumentClinic.ClinicConversion.Index, defaultValue = "0")
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class RecvIntoNode extends PythonQuaternaryClinicBuiltinNode {
        @Specialization
        static Object recvInto(VirtualFrame frame, PSocket socket, Object bufferObj, int recvlenIn, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "1") PythonBufferAccessLibrary bufferLib,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            Object buffer = getBuffer.executeWritable(frame, bufferObj);
            try {
                if (recvlenIn < 0) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEG_BUFF_SIZE_IN_RECV_INTO);
                }
                int buflen = bufferLib.getBufferLength(buffer);
                int recvlen = recvlenIn;
                if (recvlen == 0) {
                    recvlen = buflen;
                }
                if (buflen < recvlen) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.BUFF_TOO_SMALL);
                }

                checkSelectable(inliningTarget, raiseNode, socket);

                boolean directWrite = bufferLib.hasInternalByteArray(buffer);
                byte[] bytes;
                if (directWrite) {
                    bytes = bufferLib.getInternalByteArray(buffer);
                } else {
                    try {
                        bytes = new byte[recvlen];
                    } catch (OutOfMemoryError error) {
                        throw raiseNode.raise(inliningTarget, MemoryError);
                    }
                }

                final int len = recvlen;
                try {
                    int outlen = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                    s -> s.recv(socket.getFd(), bytes, 0, len, flags),
                                    false, false);
                    if (!directWrite) {
                        bufferLib.writeFromByteArray(buffer, 0, bytes, 0, outlen);
                    }
                    return outlen;
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            } finally {
                releaseBuffer.execute(frame, bufferObj);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.RecvIntoNodeClinicProviderGen.INSTANCE;
        }
    }

    // recvfrom_into(buffer[, nbytes [,flags]])
    @Builtin(name = "recvfrom_into", minNumOfPositionalArgs = 2, parameterNames = {"$self", "buffer", "nbytes", "flags"})
    @ArgumentClinic(name = "nbytes", conversion = ArgumentClinic.ClinicConversion.Index, defaultValue = "0")
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class RecvFromIntoNode extends PythonQuaternaryClinicBuiltinNode {
        @Specialization
        static Object recvFromInto(VirtualFrame frame, PSocket socket, Object bufferObj, int recvlenIn, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "1") PythonBufferAccessLibrary bufferLib,
                        @Cached GilNode gil,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            Object buffer = getBuffer.executeWritable(frame, bufferObj);
            try {
                if (recvlenIn < 0) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEG_BUFF_SIZE_IN_RECVFROM_INTO);
                }
                int buflen = bufferLib.getBufferLength(buffer);
                int recvlen = recvlenIn;
                if (recvlen == 0) {
                    recvlen = buflen;
                }
                if (buflen < recvlen) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NBYTES_GREATER_THAT_BUFF);
                }

                checkSelectable(inliningTarget, raiseNode, socket);

                boolean directWrite = bufferLib.hasInternalByteArray(buffer);
                byte[] bytes;
                if (directWrite) {
                    bytes = bufferLib.getInternalByteArray(buffer);
                } else {
                    try {
                        bytes = new byte[recvlen];
                    } catch (OutOfMemoryError error) {
                        throw raiseNode.raise(inliningTarget, MemoryError);
                    }
                }

                try {
                    RecvfromResult result = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                    s -> s.recvfrom(socket.getFd(), bytes, 0, bytes.length, flags),
                                    false, false);
                    if (!directWrite) {
                        bufferLib.writeFromByteArray(buffer, 0, bytes, 0, result.readBytes);
                    }
                    return PFactory.createTuple(context.getLanguage(inliningTarget), new Object[]{result.readBytes, makeSockAddrNode.execute(frame, inliningTarget, result.sockAddr)});
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.RecvFromIntoNodeClinicProviderGen.INSTANCE;
        }
    }

    // send(bytes[, flags])
    @Builtin(name = "send", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "buffer", "flags"})
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class SendNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        static int send(VirtualFrame frame, PSocket socket, Object bufferObj, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "1") PythonBufferAccessLibrary bufferLib,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            Object buffer = getBuffer.executeReadonly(frame, bufferObj);
            try {
                checkSelectable(inliningTarget, raiseNode, socket);

                int len = bufferLib.getBufferLength(buffer);
                byte[] bytes = bufferLib.getInternalOrCopiedByteArray(buffer);

                try {
                    return SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                    s -> s.send(socket.getFd(), bytes, 0, len, flags),
                                    true, false);
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.SendNodeClinicProviderGen.INSTANCE;
        }
    }

    // sendall(bytes[, flags])
    @Builtin(name = "sendall", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 3, parameterNames = {"$self", "buffer", "flags"})
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class SendAllNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        static Object sendAll(VirtualFrame frame, PSocket socket, Object bufferObj, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "1") PythonBufferAccessLibrary bufferLib,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            Object buffer = getBuffer.executeReadonly(frame, bufferObj);
            try {
                checkSelectable(inliningTarget, raiseNode, socket);

                int offset = 0;
                int len = bufferLib.getBufferLength(buffer);
                byte[] bytes = bufferLib.getInternalOrCopiedByteArray(buffer);

                long timeout = socket.getTimeoutNs();
                TimeoutHelper timeoutHelper = null;
                if (timeout > 0) {
                    timeoutHelper = new TimeoutHelper(timeout);
                }

                while (true) {
                    try {
                        final int offset1 = offset;
                        final int len1 = len;
                        int outlen = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                        s -> s.send(socket.getFd(), bytes, offset1, len1, flags),
                                        true, false, timeoutHelper);
                        offset += outlen;
                        len -= outlen;
                        if (len <= 0) {
                            return PNone.NONE;
                        }
                        // This can loop for a potentially long time
                        PythonContext.triggerAsyncActions(inliningTarget);
                    } catch (PosixException e) {
                        throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                    }
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.SendAllNodeClinicProviderGen.INSTANCE;
        }
    }

    // sendto(bytes, address)
    // sendto(bytes, flags, address)
    @Builtin(name = "sendto", minNumOfPositionalArgs = 3, maxNumOfPositionalArgs = 4)
    @GenerateNodeFactory
    abstract static class SendToNode extends PythonBuiltinNode {
        @Specialization
        static Object sendTo(VirtualFrame frame, PSocket socket, Object bufferObj, Object flagsOrAddress, Object maybeAddress,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "1") PythonBufferAccessLibrary bufferLib,
                        @Cached InlinedConditionProfile hasFlagsProfile,
                        @Cached PyLongAsIntNode asIntNode,
                        @Cached SocketNodes.GetSockAddrArgNode getSockAddrArgNode,
                        @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            int flags;
            Object address;
            if (hasFlagsProfile.profile(inliningTarget, maybeAddress == PNone.NO_VALUE)) {
                address = flagsOrAddress;
                flags = 0;
            } else {
                address = maybeAddress;
                flags = asIntNode.execute(frame, inliningTarget, flagsOrAddress);
            }

            Object buffer = getBuffer.executeReadonly(frame, bufferObj);
            try {
                checkSelectable(inliningTarget, raiseNode, socket);

                UniversalSockAddr addr = getSockAddrArgNode.execute(frame, socket, address, "sendto");
                auditNode.audit(frame, inliningTarget, T_SOCKET_SENDTO, socket, address);

                int len = bufferLib.getBufferLength(buffer);
                byte[] bytes = bufferLib.getInternalOrCopiedByteArray(buffer);

                try {
                    return SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                    s -> s.sendto(socket.getFd(), bytes, 0, len, flags, addr),
                                    true, false);
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }
    }

    @TruffleBoundary
    private static Object[] snapshotIterable(Object iterable) {
        Object iter = PyObjectGetIter.executeUncached(iterable);
        ArrayList<Object> items = new ArrayList<>();
        while (true) {
            try {
                items.add(PyIterNextNode.executeUncached(iter));
            } catch (IteratorExhausted e) {
                break;
            }
        }
        return items.toArray(PythonUtils.EMPTY_OBJECT_ARRAY);
    }

    @Builtin(name = "sendmsg", minNumOfPositionalArgs = 2, parameterNames = {"$self", "buffers", "ancdata", "flags", "address"}, os = PythonOS.PLATFORM_LINUX)
    @Builtin(name = "sendmsg", minNumOfPositionalArgs = 2, parameterNames = {"$self", "buffers", "ancdata", "flags", "address"}, os = PythonOS.PLATFORM_DARWIN)
    @GenerateNodeFactory
    abstract static class SendMsgNode extends PythonBuiltinNode {
        @Specialization
        static Object sendMsg(VirtualFrame frame, PSocket socket, Object buffersObj, Object ancdataObj, Object flagsObj, Object addressObj,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached GetTupleStorage getTupleStorage,
                        @Cached SequenceStorageNodes.GetItemScalarNode getTupleItem,
                        @Cached PyNumberIndexNode indexNode,
                        @Cached PyLongAsIntNode asIntNode,
                        @Cached SocketNodes.GetSockAddrArgNode getSockAddrArgNode,
                        @Cached SysModuleBuiltins.AuditNode auditNode,
                        @Cached GilNode gil,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            int flags = 0;
            if (flagsObj != PNone.NO_VALUE) {
                flags = asIntNode.execute(frame, inliningTarget, indexNode.execute(frame, inliningTarget, flagsObj));
            }
            UniversalSockAddr addr = null;
            Object auditAddr = PNone.NONE;
            if (addressObj != PNone.NO_VALUE && addressObj != PNone.NONE) {
                addr = getSockAddrArgNode.execute(frame, socket, addressObj, "sendmsg");
                auditAddr = addressObj;
            }

            Object[] rawBuffers;
            Object[] rawAncdata = PythonUtils.EMPTY_OBJECT_ARRAY;
            Object saved = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                rawBuffers = snapshotIterable(buffersObj);
                if (ancdataObj != PNone.NO_VALUE) {
                    rawAncdata = snapshotIterable(ancdataObj);
                }
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, saved);
            }

            Object[] acquiredBuffers = new Object[rawBuffers.length];
            int acquiredCount = 0;
            try {
                long totalLenLong = 0;
                for (int i = 0; i < rawBuffers.length; i++) {
                    Object buf = getBuffer.executeReadonly(frame, rawBuffers[i]);
                    acquiredBuffers[acquiredCount++] = buf;
                    totalLenLong += bufferLib.getBufferLength(buf);
                    if (totalLenLong > Integer.MAX_VALUE) {
                        throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.OverflowError, ErrorMessages.CANNOT_FIT_P_INTO_INDEXSIZED_INT, totalLenLong);
                    }
                }

                CmsgItem[] cmsgs = PosixSupport.EMPTY_CMSG_ARRAY;
                if (rawAncdata.length > 0) {
                    cmsgs = new CmsgItem[rawAncdata.length];
                    long totalCmsgSpace = 0;
                    int hdr = SocketModuleBuiltins.cmsgHeaderLen();
                    long mask = SocketModuleBuiltins.cmsgAlignMask();
                    for (int i = 0; i < rawAncdata.length; i++) {
                        Object item = rawAncdata[i];
                        if (!(item instanceof PTuple tuple)) {
                            throw raiseNode.raise(inliningTarget, TypeError, toTruffleStringUncached("sendmsg() ancillary data items must be (level, type, data) tuples"));
                        }
                        SequenceStorage ts = getTupleStorage.execute(inliningTarget, tuple);
                        if (ts.length() != 3) {
                            throw raiseNode.raise(inliningTarget, TypeError, toTruffleStringUncached("sendmsg() ancillary data items must be 3-tuples"));
                        }
                        int cLevel = asIntNode.execute(frame, inliningTarget, indexNode.execute(frame, inliningTarget, getTupleItem.execute(inliningTarget, ts, 0)));
                        int cType = asIntNode.execute(frame, inliningTarget, indexNode.execute(frame, inliningTarget, getTupleItem.execute(inliningTarget, ts, 1)));
                        Object cDataBuf = getBuffer.executeReadonly(frame, getTupleItem.execute(inliningTarget, ts, 2));
                        byte[] cBytes;
                        try {
                            cBytes = bufferLib.getCopiedByteArray(cDataBuf);
                        } finally {
                            releaseBuffer.execute(frame, cDataBuf);
                        }
                        long aligned = (cBytes.length + mask) & ~mask;
                        totalCmsgSpace += hdr + aligned;
                        if (totalCmsgSpace > Integer.MAX_VALUE) {
                            throw raiseNode.raise(inliningTarget, OSError, toTruffleStringUncached("too much ancillary data"));
                        }
                        cmsgs[i] = new CmsgItem(cLevel, cType, cBytes);
                    }
                }

                checkSelectable(inliningTarget, raiseNode, socket);
                auditNode.audit(frame, inliningTarget, T_SOCKET_SENDMSG, socket, auditAddr);

                final byte[] gathered;
                final int totalLen = (int) totalLenLong;
                if (rawBuffers.length == 0) {
                    gathered = PythonUtils.EMPTY_BYTE_ARRAY;
                } else if (rawBuffers.length == 1 && totalLen == 0) {
                    gathered = new byte[1];
                } else if (rawBuffers.length == 1) {
                    gathered = bufferLib.getInternalOrCopiedByteArray(acquiredBuffers[0]);
                } else {
                    try {
                        gathered = new byte[Math.max(1, totalLen)];
                    } catch (OutOfMemoryError e) {
                        throw raiseNode.raise(inliningTarget, MemoryError);
                    }
                    int pos = 0;
                    for (int i = 0; i < acquiredCount; i++) {
                        int blen = bufferLib.getBufferLength(acquiredBuffers[i]);
                        if (blen > 0) {
                            bufferLib.readIntoByteArray(acquiredBuffers[i], 0, gathered, pos, blen);
                            pos += blen;
                        }
                    }
                }

                final CmsgItem[] finalCmsgs = cmsgs;
                final int finalFlags = flags;
                final UniversalSockAddr finalAddr = addr;
                try {
                    return SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                    s -> s.sendmsg(socket.getFd(), gathered, 0, totalLen, finalCmsgs, finalFlags, finalAddr),
                                    true, false);
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            } finally {
                for (int i = 0; i < acquiredCount; i++) {
                    releaseBuffer.execute(frame, acquiredBuffers[i]);
                }
            }
        }
    }

    private static PList buildAncdataList(PythonLanguage language, CmsgItem[] ancdata) {
        if (ancdata == null || ancdata.length == 0) {
            return PFactory.createList(language);
        }
        Object[] tuples = new Object[ancdata.length];
        for (int i = 0; i < ancdata.length; i++) {
            CmsgItem item = ancdata[i];
            tuples[i] = PFactory.createTuple(language, new Object[]{item.level(), item.type(), PFactory.createBytes(language, item.data())});
        }
        return PFactory.createList(language, tuples);
    }

    @Builtin(name = "recvmsg", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 4, parameterNames = {"$self", "bufsize", "ancbufsize", "flags"}, os = PythonOS.PLATFORM_LINUX)
    @Builtin(name = "recvmsg", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 4, parameterNames = {"$self", "bufsize", "ancbufsize", "flags"}, os = PythonOS.PLATFORM_DARWIN)
    @ArgumentClinic(name = "bufsize", conversion = ArgumentClinic.ClinicConversion.Index)
    @ArgumentClinic(name = "ancbufsize", conversion = ArgumentClinic.ClinicConversion.Index, defaultValue = "0")
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class RecvMsgNode extends PythonQuaternaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.RecvMsgNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object recvMsg(VirtualFrame frame, PSocket socket, int bufsize, int ancbufsize, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached GilNode gil,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            if (bufsize < 0) {
                throw raiseNode.raise(inliningTarget, ValueError, toTruffleStringUncached("negative buffer size in recvmsg()"));
            }
            if (ancbufsize < 0) {
                throw raiseNode.raise(inliningTarget, ValueError, toTruffleStringUncached("negative ancillary data buffer size in recvmsg()"));
            }
            checkSelectable(inliningTarget, raiseNode, socket);
            byte[] bytes;
            try {
                bytes = new byte[bufsize];
            } catch (OutOfMemoryError e) {
                throw raiseNode.raise(inliningTarget, MemoryError);
            }
            try {
                RecvmsgResult result = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                s -> s.recvmsg(socket.getFd(), bytes, 0, bytes.length, ancbufsize, flags),
                                false, false);
                PythonLanguage language = context.getLanguage(inliningTarget);
                int actualLen = Math.min(result.readBytes(), bytes.length);
                PBytes resultBytes = actualLen == 0 ? PFactory.createEmptyBytes(language) : PFactory.createBytes(language, bytes, actualLen);
                PList ancList = buildAncdataList(language, result.ancdata());
                Object addrObj = makeSockAddrNode.execute(frame, inliningTarget, result.sockAddr());
                return PFactory.createTuple(language, new Object[]{resultBytes, ancList, result.msgFlags(), addrObj});
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }
    }

    @Builtin(name = "recvmsg_into", minNumOfPositionalArgs = 2, parameterNames = {"$self", "buffers", "ancbufsize", "flags"}, os = PythonOS.PLATFORM_LINUX)
    @Builtin(name = "recvmsg_into", minNumOfPositionalArgs = 2, parameterNames = {"$self", "buffers", "ancbufsize", "flags"}, os = PythonOS.PLATFORM_DARWIN)
    @ArgumentClinic(name = "ancbufsize", conversion = ArgumentClinic.ClinicConversion.Index, defaultValue = "0")
    @ArgumentClinic(name = "flags", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class RecvMsgIntoNode extends PythonQuaternaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.RecvMsgIntoNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object recvMsgInto(VirtualFrame frame, PSocket socket, Object buffersObj, int ancbufsize, int flags,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached GilNode gil,
                        @Cached SocketNodes.MakeSockAddrNode makeSockAddrNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            if (ancbufsize < 0) {
                throw raiseNode.raise(inliningTarget, ValueError, toTruffleStringUncached("negative ancillary data buffer size in recvmsg_into()"));
            }
            Object[] rawBuffers;
            Object saved = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                rawBuffers = snapshotIterable(buffersObj);
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, saved);
            }

            Object[] acquiredBuffers = new Object[rawBuffers.length];
            int acquiredCount = 0;
            try {
                long totalLenLong = 0;
                for (int i = 0; i < rawBuffers.length; i++) {
                    Object buf;
                    try {
                        buf = getBuffer.executeWritable(frame, rawBuffers[i]);
                    } catch (PException e) {
                        throw raiseNode.raise(inliningTarget, TypeError, ErrorMessages.S_BRACKETS_ARG_MUST_BE_READ_WRITE_BYTES_LIKE_NOT_P, "recvmsg_into", rawBuffers[i]);
                    }
                    acquiredBuffers[acquiredCount++] = buf;
                    totalLenLong += bufferLib.getBufferLength(buf);
                    if (totalLenLong > Integer.MAX_VALUE) {
                        throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.OverflowError, ErrorMessages.CANNOT_FIT_P_INTO_INDEXSIZED_INT, totalLenLong);
                    }
                }
                checkSelectable(inliningTarget, raiseNode, socket);
                int totalLen = (int) totalLenLong;
                byte[] bytes;
                try {
                    bytes = new byte[totalLen];
                } catch (OutOfMemoryError e) {
                    throw raiseNode.raise(inliningTarget, MemoryError);
                }
                try {
                    RecvmsgResult result = SocketUtils.callSocketFunctionWithRetry(frame, inliningTarget, constructAndRaiseNode, context.getPosixSupport(), gil, socket,
                                    s -> s.recvmsg(socket.getFd(), bytes, 0, bytes.length, ancbufsize, flags),
                                    false, false);
                    int remaining = Math.min(result.readBytes(), totalLen);
                    int srcOffset = 0;
                    for (int i = 0; i < acquiredCount && remaining > 0; i++) {
                        int blen = bufferLib.getBufferLength(acquiredBuffers[i]);
                        int chunk = Math.min(blen, remaining);
                        if (chunk > 0) {
                            bufferLib.writeFromByteArray(acquiredBuffers[i], 0, bytes, srcOffset, chunk);
                            srcOffset += chunk;
                            remaining -= chunk;
                        }
                    }
                    PythonLanguage language = context.getLanguage(inliningTarget);
                    PList ancList = buildAncdataList(language, result.ancdata());
                    Object addrObj = makeSockAddrNode.execute(frame, inliningTarget, result.sockAddr());
                    return PFactory.createTuple(language, new Object[]{result.readBytes(), ancList, result.msgFlags(), addrObj});
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
            } finally {
                for (int i = 0; i < acquiredCount; i++) {
                    releaseBuffer.execute(frame, acquiredBuffers[i]);
                }
            }
        }
    }

    @Builtin(name = "setblocking", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "blocking"})
    @ArgumentClinic(name = "blocking", conversion = ArgumentClinic.ClinicConversion.Boolean)
    @GenerateNodeFactory
    public abstract static class SetBlockingNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static PNone doBoolean(VirtualFrame frame, PSocket socket, boolean blocking,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            try {
                context.getPosixSupport().setBlocking(socket.getFd(), blocking);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            socket.setTimeoutNs(blocking ? -1 : 0);
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.SetBlockingNodeClinicProviderGen.INSTANCE;
        }
    }

    // settimeout(value)
    @Builtin(name = "settimeout", minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class SetTimeoutNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object setTimeout(VirtualFrame frame, PSocket socket, Object seconds,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached SocketNodes.ParseTimeoutNode parseTimeoutNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            long timeout = parseTimeoutNode.execute(frame, inliningTarget, seconds);
            socket.setTimeoutNs(timeout);
            try {
                context.getPosixSupport().setBlocking(socket.getFd(), timeout < 0);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }
    }

    // shutdown(how)
    @Builtin(name = "shutdown", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "how"})
    @ArgumentClinic(name = "how", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class ShutdownNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static Object shutdown(VirtualFrame frame, PSocket socket, int how,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            try {
                context.getPosixSupport().shutdown(socket.getFd(), how);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.ShutdownNodeClinicProviderGen.INSTANCE;
        }
    }

    // family
    @Builtin(name = "family", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class SocketFamilyNode extends PythonUnaryBuiltinNode {
        @Specialization
        int family(PSocket socket) {
            return socket.getFamily();
        }
    }

    // type
    @Builtin(name = "type", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class SocketTypeNode extends PythonUnaryBuiltinNode {
        @Specialization
        int type(PSocket socket) {
            return socket.getType();
        }
    }

    // proto
    @Builtin(name = "proto", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class SockProtoNode extends PythonUnaryBuiltinNode {
        @Specialization
        int proto(PSocket socket) {
            return socket.getProto();
        }
    }

    // fileno
    @Builtin(name = "fileno", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class SockFilenoNode extends PythonUnaryBuiltinNode {
        @Specialization
        int fileno(PSocket socket) {
            return socket.getFd();
        }
    }

    // detach
    @Builtin(name = "detach", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class SockDetachNode extends PythonUnaryBuiltinNode {
        @Specialization
        int detach(PSocket socket) {
            int fd = socket.getFd();
            socket.setFd(INVALID_FD);
            return fd;
        }
    }

    @Builtin(name = "setsockopt", minNumOfPositionalArgs = 4, numOfPositionalOnlyArgs = 5, parameterNames = {"$self", "level", "optname", "flag1", "flag2"})
    @ArgumentClinic(name = "level", conversion = ArgumentClinic.ClinicConversion.Int)
    @ArgumentClinic(name = "optname", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class SetSockOptNode extends PythonClinicBuiltinNode {
        @Specialization(guards = "isNoValue(none)")
        static Object setInt(VirtualFrame frame, PSocket socket, int level, int option, Object value, @SuppressWarnings("unused") PNone none,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Bind Node inliningTarget,
                        @Exclusive @Cached PyLongAsIntNode asIntNode,
                        @Exclusive @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            byte[] bytes;
            int len;
            try {
                int flag = asIntNode.execute(frame, inliningTarget, value);
                bytes = new byte[4];
                len = bytes.length;
                PythonUtils.ARRAY_ACCESSOR.putInt(bytes, 0, flag);
            } catch (PException e) {
                Object buffer = getBuffer.executeReadonly(frame, value);
                try {
                    len = bufferLib.getBufferLength(buffer);
                    bytes = bufferLib.getInternalOrCopiedByteArray(buffer);
                } finally {
                    releaseBuffer.execute(frame, buffer);
                }

            }
            try {
                context.getPosixSupport().setsockopt(socket.getFd(), level, option, bytes, len);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        @Specialization(guards = "isNone(none)")
        static Object setNull(VirtualFrame frame, PSocket socket, int level, int option, @SuppressWarnings("unused") PNone none, Object buflenObj,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Exclusive @Cached PyLongAsIntNode asIntNode,
                        @Exclusive @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            int buflen = asIntNode.execute(frame, inliningTarget, buflenObj);
            if (buflen < 0) {
                // GraalPython-specific because we don't have unsigned integers
                throw raiseNode.raise(inliningTarget, OSError, ErrorMessages.SETSECKOPT_BUFF_OUT_OFRANGE);
            }
            try {
                context.getPosixSupport().setsockopt(socket.getFd(), level, option, null, buflen);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            return PNone.NONE;
        }

        @Fallback
        @SuppressWarnings("unused")
        static Object error(Object self, Object level, Object option, Object flag1, Object flag2,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.SETSECKOPT_REQUIRERS_3RD_ARG_NULL);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.SetSockOptNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "getsockopt", minNumOfPositionalArgs = 3, numOfPositionalOnlyArgs = 4, parameterNames = {"$self", "level", "optname", "buflen"})
    @ArgumentClinic(name = "level", conversion = ArgumentClinic.ClinicConversion.Int)
    @ArgumentClinic(name = "optname", conversion = ArgumentClinic.ClinicConversion.Int)
    @ArgumentClinic(name = "buflen", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class GetSockOptNode extends PythonQuaternaryClinicBuiltinNode {
        @Specialization
        static Object getSockOpt(VirtualFrame frame, PSocket socket, int level, int option, int buflen,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            try {
                if (buflen == 0) {
                    byte[] result = new byte[4];
                    context.getPosixSupport().getsockopt(socket.getFd(), level, option, result, result.length);
                    return PythonUtils.ARRAY_ACCESSOR.getInt(result, 0);
                } else if (buflen > 0 && buflen < 1024) {
                    byte[] result = new byte[buflen];
                    int len = context.getPosixSupport().getsockopt(socket.getFd(), level, option, result, result.length);
                    return PFactory.createBytes(context.getLanguage(inliningTarget), result, len);
                } else {
                    throw raiseNode.raise(inliningTarget, OSError, ErrorMessages.GETSECKOPT_BUFF_OUT_OFRANGE);
                }
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SocketBuiltinsClinicProviders.GetSockOptNodeClinicProviderGen.INSTANCE;
        }
    }
}
