package me.weishu.kernelsu.ui.screen.settings

/** KeyMint KeyDescription（OID 1.3.6.1.4.1.11129.2.1.17）解析器。纯 Kotlin，可单测（_scratch/kd_test）。 */
internal object KeyDescription {

    object Level {
        const val SOFTWARE = 0
        const val TEE = 1
        const val STRONGBOX = 2
        const val UNKNOWN = -1
    }

    object BootState {
        const val VERIFIED = 0
        const val SELF_SIGNED = 1
        const val UNVERIFIED = 2
        const val FAILED = 3
        const val UNKNOWN = -1
    }

    data class Parsed(
        val securityLevel: Int,
        val keymasterLevel: Int,
        val verifiedBootState: Int,
        val deviceLocked: Boolean?,
        val osVersion: Int?,
        val osPatchLevel: Int?,
        /**
         * attestationChallenge（KeyDescription 第 5 个字段，索引 4）的原始字节。
         * null 表示字段缺失或不是 OCTET STRING，调用方必须按"未验证"处理。
         */
        val challenge: ByteArray? = null,
    ) {
        // data class 里带 ByteArray 时默认 equals 只比引用；这里按内容比较，避免测试/缓存误判。
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Parsed) return false
            return securityLevel == other.securityLevel &&
                keymasterLevel == other.keymasterLevel &&
                verifiedBootState == other.verifiedBootState &&
                deviceLocked == other.deviceLocked &&
                osVersion == other.osVersion &&
                osPatchLevel == other.osPatchLevel &&
                challenge.contentEquals(other.challenge)
        }

        override fun hashCode(): Int {
            var result = securityLevel
            result = 31 * result + keymasterLevel
            result = 31 * result + verifiedBootState
            result = 31 * result + (deviceLocked?.hashCode() ?: 0)
            result = 31 * result + (osVersion ?: 0)
            result = 31 * result + (osPatchLevel ?: 0)
            result = 31 * result + (challenge?.contentHashCode() ?: 0)
            return result
        }
    }

    private const val TAG_BOOLEAN = 1
    private const val TAG_INTEGER = 2
    private const val TAG_OCTET_STRING = 4
    private const val TAG_ENUMERATED = 10
    private const val TAG_SEQUENCE = 16
    private const val TAG_ROOT_OF_TRUST = 704
    private const val TAG_OS_VERSION = 705
    private const val TAG_OS_PATCH_LEVEL = 706
    /** KeyDescription 第 5 个字段：attestationChallenge（索引 2 是 keyMintVersion INTEGER）。 */
    private const val CHALLENGE_INDEX = 4

    /**
     * X.509 扩展的 `getExtensionValue()` 外面还包着一层 OCTET STRING，先剥掉。
     * 返回 null 表示结构不认识（调用方按"拿不到证明"处理，不要猜）。
     */
    fun unwrapOctetString(extensionValue: ByteArray): ByteArray? {
        val nodes = Der.parse(extensionValue)
        if (nodes.size != 1) return null
        if (nodes[0].tag != TAG_OCTET_STRING) return null
        // OCTET STRING 是**原始类型**：要取的是 value()，不是 content()（后者只对构造类型有效）。
        return nodes[0].value()
    }

    /** [der] 是整个 KeyDescription SEQUENCE 的字节（已剥掉外层 OCTET STRING）。 */
    fun parse(der: ByteArray): Parsed? = try {
        val top = Der.parse(der)
        if (top.isEmpty()) return null
        val fields = top[0].children()
        if (fields.isEmpty()) return null
        var securityLevel = Level.UNKNOWN
        var keymasterLevel = Level.UNKNOWN
        if (fields.size >= 4) {
            securityLevel = Der.smallInt(fields[1].value()) ?: Level.UNKNOWN
            keymasterLevel = Der.smallInt(fields[3].value()) ?: Level.UNKNOWN
        }
        // KeyDescription ::= SEQUENCE {
        //   attestationVersion INTEGER, attestationSecurityLevel SecurityLevel,
        //   keyMintVersion INTEGER, keyMintSecurityLevel SecurityLevel,
        //   attestationChallenge OCTET_STRING, uniqueId OCTET_STRING,
        //   softwareEnforced AuthorizationList, hardwareEnforced AuthorizationList }
        // 所以 challenge 是索引 4（不是索引 2）；仅接受 OCTET STRING，其它一律视为缺失。
        val challenge = fields.getOrNull(CHALLENGE_INDEX)
            ?.takeIf { it.tag == TAG_OCTET_STRING }
            ?.value()
        var bootState = BootState.UNKNOWN
        var locked: Boolean? = null
        var osVersion: Int? = null
        var osPatch: Int? = null
        // 第 7、8 个元素才是两个 AuthorizationList（前 6 个是版本/级别/挑战/唯一 ID）。
        for (i in 6 until fields.size) {
            for (item in fields[i].children()) {
                when (item.tag) {
                    TAG_ROOT_OF_TRUST -> {
                        // [704] EXPLICIT RootOfTrust（SEQUENCE）；兼容隐式写法：
                        // RootOfTrust ::= SEQUENCE {
                        //   verifiedBootKey OCTET_STRING, deviceLocked BOOLEAN,
                        //   verifiedBootState ENUMERATED, verifiedBootHash OCTET_STRING }
                        // 字段是普通标签（不是 [0]/[1] 上下文标签），按 BOOLEAN/ENUMERATED 找。
                        val body = sequenceBody(item)
                        body.firstOrNull { it.tag == TAG_BOOLEAN }?.let {
                            locked = Der.bool(it.value())
                        }
                        body.firstOrNull { it.tag == TAG_ENUMERATED }?.let {
                            bootState = Der.smallInt(it.value()) ?: BootState.UNKNOWN
                        }
                    }
                    // [705]/[706] 是 EXPLICIT INTEGER，内容里还有一层 INTEGER TLV；
                    // 旧实现直接把带标签的字节当整数读，osVersion/osPatchLevel 会算错。
                    TAG_OS_VERSION -> osVersion = explicitInt(item)
                    TAG_OS_PATCH_LEVEL -> osPatch = explicitInt(item)
                }
            }
        }
        Parsed(securityLevel, keymasterLevel, bootState, locked, osVersion, osPatch, challenge)
    } catch (_: Throwable) {
        null
    }

    /** [item] 是 EXPLICIT 包装的 SEQUENCE 时取其内容；隐式写法直接返回子节点。 */
    private fun sequenceBody(item: Der): List<Der> {
        val children = item.children()
        val single = children.singleOrNull()
        return if (single != null && single.tag == TAG_SEQUENCE) single.children() else children
    }

    /** [item] 是 EXPLICIT INTEGER 时剥掉内层 INTEGER 标签；隐式写法直接读值。 */
    private fun explicitInt(item: Der): Int? {
        val children = item.children()
        if (children.isEmpty()) return Der.integer(item.value())
        val inner = children.singleOrNull() ?: return null
        if (inner.tag != TAG_INTEGER) return null
        return Der.integer(inner.value())
    }

    /**
     * 极简 DER 走查器：只读 tag / 长度 / 子节点。
     *
     * 每个节点持有自己被解析时的那段 `src`，所以 [value] / [children] 都不需要参数 ——
     * 这就是"偏移量相对谁"这个坑的唯一可靠解法。
     */
    internal class Der private constructor(
        val tag: Int,
        private val src: ByteArray,
        private val valueStart: Int,
        private val valueEnd: Int,
        private val constructed: Boolean,
    ) {
        /** 本节点的值字节。 */
        fun value(): ByteArray = src.copyOfRange(valueStart, valueEnd)

        /** 构造类型节点的内容；原始类型返回空数组（调用方无需区分 null/空）。 */
        fun content(): ByteArray? = if (constructed) src.copyOfRange(valueStart, valueEnd) else null

        /** 子节点；原始类型返回空列表。 */
        fun children(): List<Der> = content()?.let { Der.parse(it) } ?: emptyList()

        companion object {
            fun parse(src: ByteArray, from: Int = 0, to: Int = src.size): List<Der> {
                val out = ArrayList<Der>()
                var i = from
                while (i < to) {
                    val first = src[i].toInt() and 0xFF
                    var cursor = i + 1
                    var tagNumber = first and 0x1F
                    if (tagNumber == 0x1F) {
                        tagNumber = 0
                        while (cursor < to) {
                            val b = src[cursor].toInt() and 0xFF
                            cursor++
                            tagNumber = (tagNumber shl 7) or (b and 0x7F)
                            if (b and 0x80 == 0) break
                        }
                    }
                    if (cursor >= to) break
                    val lenByte = src[cursor].toInt() and 0xFF
                    cursor++
                    val length: Int
                    if (lenByte and 0x80 == 0) {
                        length = lenByte
                    } else {
                        val n = lenByte and 0x7F
                        if (n <= 0 || n > 4 || cursor + n > to) break
                        var value = 0
                        for (k in 0 until n) {
                            value = (value shl 8) or (src[cursor + k].toInt() and 0xFF)
                        }
                        cursor += n
                        length = value
                    }
                    if (length < 0 || cursor + length > to) break
                    out += Der(tagNumber, src, cursor, cursor + length, first and 0x20 != 0)
                    i = cursor + length
                }
                return out
            }

            fun smallInt(bytes: ByteArray): Int? {
                if (bytes.isEmpty() || bytes.size > 4) return null
                var v = 0
                for (b in bytes) v = (v shl 8) or (b.toInt() and 0xFF)
                return v
            }

            fun integer(bytes: ByteArray): Int? = smallInt(bytes)

            fun bool(bytes: ByteArray): Boolean? =
                if (bytes.isEmpty()) null else bytes[0].toInt() != 0
        }
    }
}
