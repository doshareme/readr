package labs.dx.tts.engine

import android.os.Build
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Which build of the Phonon native library this CPU can run, if any.
 *
 * Two arm64 builds ship:
 * - `libptts_ffi.so` is compiled for ARMv8.2-A (`+dotprod,+fp16`). It uses half-precision vector
 *   arithmetic and dot-product instructions with no runtime fallback, so on an ARMv8.0 core
 *   (Cortex-A53/A57/A72/A73: Exynos 9610, Snapdragon 835 and older, many budget chips) the first
 *   model load dies with SIGILL. Nothing can catch that, so the choice is made before loading.
 * - `libptts_ffi_v80.so` is the same library built for baseline ARMv8.0 (the upstream
 *   `ARM64_FEATURES=` option in android/build.sh). Its FP16 and dot-product kernels are behind
 *   runtime CPU detection, so it runs on any arm64 phone, just without those fast kernels.
 *
 * The x86_64 build (emulators) needs AVX2, FMA and F16C.
 *
 * Detection reads the kernel's hardware capability bits from /proc/self/auxv, falling back to the
 * "Features"/"flags" line of /proc/cpuinfo. No native code is involved.
 */
object PhononCpuSupport {
    private const val Tag = "PhononCpuSupport"

    private const val FastLibrary = "ptts_ffi"
    private const val BaselineLibrary = "ptts_ffi_v80"

    // arm64 AT_HWCAP bits (linux/arch/arm64/include/uapi/asm/hwcap.h).
    private const val AtHwcap = 16L
    private const val HwcapFphp = 1L shl 9
    private const val HwcapAsimdhp = 1L shl 10
    private const val HwcapAsimddp = 1L shl 20

    /** The library name for `Native.load`, or null when no shipped build runs on this CPU. */
    val libraryName: String? by lazy {
        val name = runCatching { detect() }.getOrElse { error ->
            Log.w(Tag, "CPU feature detection failed; using the baseline Phonon build", error)
            if (Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") BaselineLibrary else null
        }
        Log.i(Tag, "Phonon library for this CPU: ${name ?: "none"} (abis=${Build.SUPPORTED_ABIS.joinToString()})")
        name
    }

    val isSupported: Boolean get() = libraryName != null

    /** True when only the baseline build runs here: Phonon works but synthesizes more slowly. */
    val usesBaselineBuild: Boolean get() = libraryName == BaselineLibrary

    private fun detect(): String? = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> if (hasArmV82Features()) FastLibrary else BaselineLibrary
        "x86_64" -> if (cpuFeatures().containsAll(listOf("avx2", "fma", "f16c"))) FastLibrary else null
        // No Phonon library is shipped for 32-bit ABIs.
        else -> null
    }

    private fun hasArmV82Features(): Boolean {
        val hwcap = readAuxvHwcap()
        return if (hwcap != null) {
            hwcap and HwcapFphp != 0L && hwcap and HwcapAsimdhp != 0L && hwcap and HwcapAsimddp != 0L
        } else {
            cpuFeatures().containsAll(listOf("fphp", "asimdhp", "asimddp"))
        }
    }

    /** AT_HWCAP from the auxiliary vector: pairs of native-endian 64-bit (type, value). */
    private fun readAuxvHwcap(): Long? {
        val bytes = runCatching { File("/proc/self/auxv").readBytes() }.getOrNull() ?: return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        while (buffer.remaining() >= 16) {
            val type = buffer.long
            val value = buffer.long
            if (type == 0L) break
            if (type == AtHwcap) return value
        }
        return null
    }

    /** The CPU feature words every core reports; a feature counts only if all cores have it. */
    private fun cpuFeatures(): Set<String> {
        val lines = File("/proc/cpuinfo").readLines()
            .filter { it.startsWith("Features") || it.startsWith("flags") }
            .map { line -> line.substringAfter(':').trim().split(Regex("\\s+")).toSet() }
        return lines.reduceOrNull { all, next -> all intersect next } ?: emptySet()
    }
}
