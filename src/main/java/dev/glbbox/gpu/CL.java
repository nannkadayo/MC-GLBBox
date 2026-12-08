package dev.glbbox.gpu;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Minimal OpenCL 1.2 binding on top of the Java foreign-function API (no native dependencies to ship: the driver's
 * OpenCL.dll / libOpenCL.so is looked up at runtime). Everything throws {@link CLException} on a non-zero status.
 */
final class CL {
    static final class CLException extends RuntimeException {
        CLException(String what, int code) {
            super(what + " failed with OpenCL error " + code);
        }

        CLException(String message) {
            super(message);
        }
    }

    /** A device buffer. */
    static final class Buf {
        final MemorySegment mem;
        final long size;

        Buf(MemorySegment mem, long size) {
            this.mem = mem;
            this.size = size;
        }
    }

    static final long CL_DEVICE_TYPE_GPU = 1L << 2;
    static final int CL_DEVICE_NAME = 0x102B;
    static final int CL_DEVICE_GLOBAL_MEM_SIZE = 0x101F;
    static final int CL_DEVICE_MAX_MEM_ALLOC_SIZE = 0x1010;
    static final int CL_DEVICE_EXTENSIONS = 0x1030;
    static final int CL_PROGRAM_BUILD_LOG = 0x1183;
    static final long CL_MEM_READ_WRITE = 1L;
    static final long CL_MEM_READ_ONLY = 1L << 2;

    private final Linker linker = Linker.nativeLinker();
    private final SymbolLookup lib;
    private final Arena arena = Arena.ofShared();

    private final MethodHandle getPlatformIDs, getDeviceIDs, getDeviceInfo, createContext, createQueue, createProgram,
            buildProgram, getBuildInfo, createKernel, createBuffer, writeBuffer, readBuffer, setKernelArg, ndRange, finish,
            releaseMem, releaseKernel, releaseProgram, releaseQueue, releaseContext;

    MemorySegment context, queue, device;
    String deviceName = "?";
    long deviceMem, deviceMaxAlloc;
    String deviceExtensions = "";

    CL() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String name = os.contains("win") ? "OpenCL.dll" : os.contains("mac") ? "/System/Library/Frameworks/OpenCL.framework/OpenCL" : "libOpenCL.so.1";
        lib = SymbolLookup.libraryLookup(name, arena);
        getPlatformIDs = h("clGetPlatformIDs", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS));
        getDeviceIDs = h("clGetDeviceIDs", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS));
        getDeviceInfo = h("clGetDeviceInfo", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS, ADDRESS));
        createContext = h("clCreateContext", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        createQueue = h("clCreateCommandQueue", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));
        createProgram = h("clCreateProgramWithSource", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
        buildProgram = h("clBuildProgram", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        getBuildInfo = h("clGetProgramBuildInfo", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS, ADDRESS));
        createKernel = h("clCreateKernel", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        createBuffer = h("clCreateBuffer", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG, JAVA_LONG, ADDRESS, ADDRESS));
        writeBuffer = h("clEnqueueWriteBuffer", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG,
                ADDRESS, JAVA_INT, ADDRESS, ADDRESS));
        readBuffer = h("clEnqueueReadBuffer", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG,
                ADDRESS, JAVA_INT, ADDRESS, ADDRESS));
        setKernelArg = h("clSetKernelArg", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS));
        ndRange = h("clEnqueueNDRangeKernel", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS,
                ADDRESS, JAVA_INT, ADDRESS, ADDRESS));
        finish = h("clFinish", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        releaseMem = h("clReleaseMemObject", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        releaseKernel = h("clReleaseKernel", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        releaseProgram = h("clReleaseProgram", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        releaseQueue = h("clReleaseCommandQueue", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        releaseContext = h("clReleaseContext", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    }

    private MethodHandle h(String fn, FunctionDescriptor fd) {
        return linker.downcallHandle(lib.find(fn).orElseThrow(() -> new CLException("OpenCL symbol not found: " + fn)), fd);
    }

    private static void check(int code, String what) {
        if (code != 0) throw new CLException(what, code);
    }

    private static int err(MemorySegment e) {
        return e.get(JAVA_INT, 0);
    }

    // ------------------------------------------------------------------ setup

    /** Picks the first GPU device of any platform and creates a context and an in-order queue. */
    void init() {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment num = a.allocate(4);
            check((int) getPlatformIDs.invoke(0, MemorySegment.NULL, num), "clGetPlatformIDs");
            int np = num.get(JAVA_INT, 0);
            if (np <= 0) throw new CLException("no OpenCL platform installed");
            MemorySegment plats = a.allocate(8L * np);
            check((int) getPlatformIDs.invoke(np, plats, MemorySegment.NULL), "clGetPlatformIDs");
            MemorySegment dev = null;
            for (int i = 0; i < np && dev == null; i++) {
                MemorySegment p = plats.getAtIndex(ADDRESS, i);
                MemorySegment nd = a.allocate(4);
                int rc = (int) getDeviceIDs.invoke(p, CL_DEVICE_TYPE_GPU, 0, MemorySegment.NULL, nd);
                if (rc != 0 || nd.get(JAVA_INT, 0) <= 0) continue;
                MemorySegment ds = a.allocate(8);
                check((int) getDeviceIDs.invoke(p, CL_DEVICE_TYPE_GPU, 1, ds, MemorySegment.NULL), "clGetDeviceIDs");
                dev = ds.get(ADDRESS, 0);
            }
            if (dev == null) throw new CLException("no OpenCL GPU device found");
            device = dev;
            deviceName = infoString(a, CL_DEVICE_NAME);
            deviceExtensions = infoString(a, CL_DEVICE_EXTENSIONS);
            deviceMem = infoLong(a, CL_DEVICE_GLOBAL_MEM_SIZE);
            deviceMaxAlloc = infoLong(a, CL_DEVICE_MAX_MEM_ALLOC_SIZE);

            MemorySegment e = a.allocate(4);
            MemorySegment devs = a.allocate(8);
            devs.set(ADDRESS, 0, device);
            context = (MemorySegment) createContext.invoke(MemorySegment.NULL, 1, devs, MemorySegment.NULL, MemorySegment.NULL, e);
            check(err(e), "clCreateContext");
            queue = (MemorySegment) createQueue.invoke(context, device, 0L, e);
            check(err(e), "clCreateCommandQueue");
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("OpenCL initialisation failed: " + t);
        }
    }

    private String infoString(Arena a, int param) throws Throwable {
        MemorySegment sz = a.allocate(8);
        check((int) getDeviceInfo.invoke(device, param, 0L, MemorySegment.NULL, sz), "clGetDeviceInfo");
        long n = sz.get(JAVA_LONG, 0);
        MemorySegment buf = a.allocate(n + 1);
        check((int) getDeviceInfo.invoke(device, param, n, buf, MemorySegment.NULL), "clGetDeviceInfo");
        return buf.getString(0, StandardCharsets.UTF_8).trim();
    }

    private long infoLong(Arena a, int param) throws Throwable {
        MemorySegment buf = a.allocate(8);
        check((int) getDeviceInfo.invoke(device, param, 8L, buf, MemorySegment.NULL), "clGetDeviceInfo");
        return buf.get(JAVA_LONG, 0);
    }

    MemorySegment buildKernels(String source, String options, MemorySegment[] kernelsOut, String... names) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment e = a.allocate(4);
            MemorySegment src = a.allocateFrom(source, StandardCharsets.UTF_8);
            MemorySegment strs = a.allocate(8);
            strs.set(ADDRESS, 0, src);
            MemorySegment lens = a.allocate(8);
            lens.set(JAVA_LONG, 0, src.byteSize() - 1);
            MemorySegment prog = (MemorySegment) createProgram.invoke(context, 1, strs, lens, e);
            check(err(e), "clCreateProgramWithSource");
            MemorySegment devs = a.allocate(8);
            devs.set(ADDRESS, 0, device);
            int rc = (int) buildProgram.invoke(prog, 1, devs, a.allocateFrom(options, StandardCharsets.UTF_8), MemorySegment.NULL, MemorySegment.NULL);
            if (rc != 0) {
                MemorySegment sz = a.allocate(8);
                getBuildInfo.invoke(prog, device, CL_PROGRAM_BUILD_LOG, 0L, MemorySegment.NULL, sz);
                long n = sz.get(JAVA_LONG, 0);
                MemorySegment log = a.allocate(n + 1);
                getBuildInfo.invoke(prog, device, CL_PROGRAM_BUILD_LOG, n, log, MemorySegment.NULL);
                throw new CLException("OpenCL kernel build failed (" + rc + "): " + log.getString(0, StandardCharsets.UTF_8));
            }
            for (int i = 0; i < names.length; i++) {
                kernelsOut[i] = (MemorySegment) createKernel.invoke(prog, a.allocateFrom(names[i]), e);
                check(err(e), "clCreateKernel(" + names[i] + ")");
            }
            return prog;
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("OpenCL build failed: " + t);
        }
    }

    // ------------------------------------------------------------------ buffers

    Buf buffer(long bytes, boolean readOnly) {
        long size = Math.max(16, bytes);
        try (Arena a = Arena.ofConfined()) {
            MemorySegment e = a.allocate(4);
            MemorySegment m = (MemorySegment) createBuffer.invoke(context, readOnly ? CL_MEM_READ_ONLY : CL_MEM_READ_WRITE, size, MemorySegment.NULL, e);
            check(err(e), "clCreateBuffer(" + size + " bytes)");
            return new Buf(m, size);
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("clCreateBuffer failed: " + t);
        }
    }

    void release(Buf b) {
        if (b == null) return;
        try {
            releaseMem.invoke(b.mem);
        } catch (Throwable ignored) {
        }
    }

    private void write(Buf b, MemorySegment host, long bytes) throws Throwable {
        check((int) writeBuffer.invoke(queue, b.mem, 1, 0L, bytes, host, 0, MemorySegment.NULL, MemorySegment.NULL), "clEnqueueWriteBuffer");
    }

    void writeFloats(Buf b, float[] src, int count) {
        if (count <= 0) return;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment host = a.allocate(4L * count, 8);
            MemorySegment.copy(src, 0, host, JAVA_FLOAT, 0, count);
            write(b, host, 4L * count);
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("write failed: " + t);
        }
    }

    void writeInts(Buf b, int[] src, int count) {
        if (count <= 0) return;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment host = a.allocate(4L * count, 8);
            MemorySegment.copy(src, 0, host, JAVA_INT, 0, count);
            write(b, host, 4L * count);
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("write failed: " + t);
        }
    }

    void writeBytes(Buf b, byte[] src, int count) {
        if (count <= 0) return;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment host = a.allocate(count, 8);
            MemorySegment.copy(src, 0, host, JAVA_BYTE, 0, count);
            write(b, host, count);
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("write failed: " + t);
        }
    }

    void readBytes(Buf b, byte[] dst, int count) {
        if (count <= 0) return;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment host = a.allocate(count, 8);
            check((int) readBuffer.invoke(queue, b.mem, 1, 0L, (long) count, host, 0, MemorySegment.NULL, MemorySegment.NULL), "clEnqueueReadBuffer");
            MemorySegment.copy(host, JAVA_BYTE, 0, dst, 0, count);
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("read failed: " + t);
        }
    }

    // ------------------------------------------------------------------ kernels

    void argBuf(MemorySegment kernel, int index, Buf b) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment v = a.allocate(8);
            v.set(ADDRESS, 0, b.mem);
            check((int) setKernelArg.invoke(kernel, index, 8L, v), "clSetKernelArg(" + index + ")");
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("clSetKernelArg failed: " + t);
        }
    }

    void argInt(MemorySegment kernel, int index, int value) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment v = a.allocate(4);
            v.set(JAVA_INT, 0, value);
            check((int) setKernelArg.invoke(kernel, index, 4L, v), "clSetKernelArg(" + index + ")");
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("clSetKernelArg failed: " + t);
        }
    }

    void argLong(MemorySegment kernel, int index, long value) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment v = a.allocate(8);
            v.set(JAVA_LONG, 0, value);
            check((int) setKernelArg.invoke(kernel, index, 8L, v), "clSetKernelArg(" + index + ")");
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("clSetKernelArg failed: " + t);
        }
    }

    void run(MemorySegment kernel, long globalSize) {
        if (globalSize <= 0) return;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment g = a.allocate(8);
            g.set(JAVA_LONG, 0, globalSize);
            check((int) ndRange.invoke(queue, kernel, 1, MemorySegment.NULL, g, MemorySegment.NULL, 0, MemorySegment.NULL, MemorySegment.NULL),
                    "clEnqueueNDRangeKernel");
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("kernel launch failed: " + t);
        }
    }

    void sync() {
        try {
            check((int) finish.invoke(queue), "clFinish");
        } catch (CLException ex) {
            throw ex;
        } catch (Throwable t) {
            throw new CLException("clFinish failed: " + t);
        }
    }

    void close(MemorySegment[] kernels, MemorySegment program) {
        try {
            for (MemorySegment k : kernels) if (k != null) releaseKernel.invoke(k);
            if (program != null) releaseProgram.invoke(program);
            if (queue != null) releaseQueue.invoke(queue);
            if (context != null) releaseContext.invoke(context);
        } catch (Throwable ignored) {
        }
    }
}
