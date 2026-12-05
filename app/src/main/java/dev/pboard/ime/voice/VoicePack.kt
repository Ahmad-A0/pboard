package dev.pboard.ime.voice

import android.content.Context
import android.content.res.AssetManager
import dalvik.system.PathClassLoader
import dev.pboard.packs.PackHandle
import dev.pboard.packs.PackSource
import java.lang.reflect.Method

/**
 * Voice typing's speech recogniser lives in the separately installed voice pack (dev.pboard.pack.voice.en, module
 * :voicepack): the engine chosen in docs/voice-eval.md (X-ASR 480 ms streaming transducer on sherpa-onnx), ~200 MB, so
 * pboard itself carries no speech code or model. The pack is either installed as an app, or (online build) downloaded
 * into pboard's own storage (dev.pboard.packs).
 *
 * As with the scan pack (dev.pboard.ime.scan.Ocr), the pack is used only when it is signed with pboard's own key; its
 * engine is loaded with a class loader of its own (parent: the framework) and called by reflection with arrays, strings
 * and the pack's AssetManager. Audio never leaves the process.
 */
object VoicePack {
    const val PACK = "dev.pboard.pack.voice.en"
    /**
     * Optional data-only pack (module :voicepackaccurate): NVIDIA parakeet-tdt_ctc-110m (CC-BY-4.0) for a final
     * re-decode of each utterance on the voice pack's engine (API 2). Used when installed, off otherwise.
     */
    const val ACCURATE_PACK = "dev.pboard.pack.voice.en.accurate"
    private const val ENGINE = "dev.pboard.pack.voice.VoiceEngine"
    /** The engine's JNI library: a copy without it for this device's ABI is not usable. */
    private const val ENGINE_LIB = "libsherpa-onnx-jni.so"
    /** Oldest engine API this pboard works with; the final pass needs [FINAL_API]. */
    private const val MIN_API = 1
    private const val FINAL_API = 2

    /**
     * The voice pack, if present (installed pack app signed with pboard's key, or downloaded by the online build and
     * verified, [PackSource]) with native code for this device's ABI.
     */
    fun pack(context: Context): PackHandle? = PackSource.resolve(context, PACK, ENGINE_LIB)

    fun available(context: Context): Boolean = pack(context) != null

    /** The accurate pack, if present (installed or downloaded, signed with pboard's key). */
    fun accurate(context: Context): Boolean = accuratePack(context) != null

    private fun accuratePack(context: Context): PackHandle? = PackSource.resolve(context, ACCURATE_PACK)

    /** The pack's engine (reflection handles; the native model is loaded by [Engine.load]). */
    class Engine internal constructor(cls: Class<*>, private val assets: AssetManager, api: Int,
                                      private val finalAssets: AssetManager?) {
        private val load: Method = cls.getMethod("load", AssetManager::class.java)
        private val begin: Method = cls.getMethod("begin")
        private val accept: Method = cls.getMethod("accept", FloatArray::class.java, Int::class.javaPrimitiveType)
        private val endpoint: Method = cls.getMethod("endpoint")
        private val finish: Method = cls.getMethod("finish")
        private val release: Method = cls.getMethod("release")
        private val loadFinal: Method? =
            if (api >= FINAL_API) cls.getMethod("loadFinal", AssetManager::class.java) else null
        private val decodeFinal: Method? =
            if (api >= FINAL_API) cls.getMethod("decodeFinal", FloatArray::class.java, Int::class.javaPrimitiveType) else null
        /** Whether a final pass will run (accurate pack installed and the engine supports it). */
        val hasFinal: Boolean = finalAssets != null && loadFinal != null

        /** Loads the model (seconds; worker thread only). */
        fun load() {
            load.invoke(null, assets)
            if (hasFinal) loadFinal!!.invoke(null, finalAssets)
        }
        fun begin() { begin.invoke(null) }
        /** Feeds audio and returns the running text of the current utterance. */
        fun accept(samples: FloatArray, n: Int): String = accept.invoke(null, samples, n) as String
        /** The final text of an utterance the recogniser just closed (trailing silence), else null. */
        fun endpoint(): String? = endpoint.invoke(null) as String?
        /** Flushes after the user stopped; the last utterance's final text. */
        fun finish(): String = finish.invoke(null) as String
        fun release() { release.invoke(null) }
        /** The accurate pack's text for one whole utterance ("" without a final pass). */
        fun decodeFinal(samples: FloatArray, n: Int): String =
            if (hasFinal) decodeFinal!!.invoke(null, samples, n) as String else ""
    }

    @Volatile private var engine: Pair<String, Engine>? = null
    /** The engine class per voice-pack copy: its native library can be opened by one class loader only. */
    private var engineClass: Pair<String, Class<*>>? = null

    /** The engine of the voice pack (cached per copy of the voice pack and of the accurate pack). */
    @Synchronized
    fun engine(context: Context): Engine {
        val pack = pack(context) ?: error("voice pack not installed")
        val acc = accuratePack(context)
        val stamp = pack.stamp + "|" + (acc?.stamp ?: "")
        engine?.let { (s, e) -> if (s == stamp) return e }
        val cls = engineClass?.takeIf { it.first == pack.stamp }?.second ?: run {
            val loader = PathClassLoader(pack.apkPath, pack.libDir, ClassLoader.getSystemClassLoader())
            loader.loadClass(ENGINE).also { engineClass = pack.stamp to it }
        }
        val api = cls.getField("API").getInt(null)
        check(api >= MIN_API) { "voice pack API $api, expected $MIN_API or later" }
        val e = Engine(cls, pack.assets, api, acc?.assets)
        engine = stamp to e
        return e
    }
}
