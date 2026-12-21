package dev.arch.gboardairewrite.patches

import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

internal data class AppStartupTargets(
    val ownerClass: MutableClass,
    val onCreateMethod: MutableMethod,
)

internal data class ImeLifecycleTargets(
    val imeClass: MutableClass,
    val onStartInputView: MutableMethod,
    val onStartInput: MutableMethod,
    val onFinishInputView: MutableMethod,
    val onFinishInput: MutableMethod,
    val onWindowHidden: MutableMethod,
    val onDestroy: MutableMethod,
)

internal data class GenAiTargets(
    val grpcClientClass: MutableClass,
    val promptMethod: MutableMethod,
    val promptMethodName: String,
    val modelRegister: Int?,
    val modelInsertIndex: Int?,
    val metricsSingletonClass: String,
    val metricsSingletonMethod: String,
    val messageClass: String,
    val messageTextFactory: String,
    val immutableListClass: String,
    val immutableListOfMethod: String,
    val responseClass: String,
    val responseTextField: String,
    val responseStatusField: String,
    val nativePrompterClass: String,
    val nativeParseDraftsMethod: String,
)

internal object AiRewriteDynamicResolver {
    private const val INPUT_METHOD_SERVICE_TYPE = "Landroid/inputmethodservice/InputMethodService;"
    private const val HILT_LATIN_APP_TYPE =
        "Lcom/google/android/apps/inputmethod/latin/HiltLatinApp;"
    private const val ANDROID_APPLICATION_TYPE = "Landroid/app/Application;"
    private const val EDITOR_INFO_TYPE = "Landroid/view/inputmethod/EditorInfo;"
    private const val CONTEXT_TYPE = "Landroid/content/Context;"
    private const val STRING_TYPE = "Ljava/lang/String;"
    private const val GENAI_GRPC_CLIENT_LOGGER =
        "com/google/android/libraries/inputmethod/genai/GenAiGrpcClient"
    private const val CONVERSATIONAL_PROMPTER_TYPE =
        "Lcom/google/android/libraries/inputmethod/genai/conversational/ConversationalRewritePrompterImpl;"
    private const val NATIVE_PARSE_DRAFTS_METHOD = "nativeParseResponseDrafts"
    private const val PROMPT_REQUEST_BITS = 8192L

    fun resolveImeLifecycleTargets(context: BytecodePatchContext): ImeLifecycleTargets {
        val candidates = mutableListOf<ClassDef>()
        context.classDefForEach { cls ->
            if (cls.superclass == INPUT_METHOD_SERVICE_TYPE &&
                cls.methods.any {
                    it.name == "onStartInputView" &&
                        it.parameterTypes.map { p -> p.toString() } == listOf(EDITOR_INFO_TYPE, "Z") &&
                        it.returnType == "V" &&
                        it.implementation != null
                }
            ) {
                candidates.add(cls)
            }
        }
        val owner = candidates.singleOrNull()
            ?: candidates.firstOrNull { cls ->
                cls.methods.any { it.containsString("GoogleInputMethodService") }
            }
            ?: throw PatchException(
                "Could not locate Gboard InputMethodService subclass (found ${candidates.size} candidates)",
            )

        val mutableOwner = context.mutableClassDefBy(owner.type)

        fun findMethod(name: String, vararg params: String): MutableMethod =
            mutableOwner.methods.firstOrNull { m ->
                m.name == name &&
                    m.returnType == "V" &&
                    m.parameterTypes.map { it.toString() } == params.toList() &&
                    m.implementation != null
            } ?: throw PatchException("Missing lifecycle method ${owner.type}->$name(${params.joinToString("")})V")

        return ImeLifecycleTargets(
            imeClass = mutableOwner,
            onStartInputView = findMethod("onStartInputView", EDITOR_INFO_TYPE, "Z"),
            onStartInput = findMethod("onStartInput", EDITOR_INFO_TYPE, "Z"),
            onFinishInputView = findMethod("onFinishInputView", "Z"),
            onFinishInput = findMethod("onFinishInput"),
            onWindowHidden = findMethod("onWindowHidden"),
            onDestroy = findMethod("onDestroy"),
        )
    }

    fun resolveAppStartupTargets(context: BytecodePatchContext): AppStartupTargets? {
        var curType: String? = HILT_LATIN_APP_TYPE
        var depth = 0
        while (curType != null && curType != ANDROID_APPLICATION_TYPE && depth < 12) {
            val clsDef = context.classDefByOrNull(curType) ?: break
            val hasOnCreate = clsDef.methods.any { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    method.name == "onCreate" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == "V" &&
                    method.implementation != null
            }
            if (hasOnCreate) {
                val owner = context.mutableClassDefBy(clsDef.type)
                val onCreate = owner.methods.first { method ->
                    !AccessFlags.STATIC.isSet(method.accessFlags) &&
                        method.name == "onCreate" &&
                        method.parameterTypes.isEmpty() &&
                        method.returnType == "V" &&
                        method.implementation != null
                }
                return AppStartupTargets(ownerClass = owner, onCreateMethod = onCreate)
            }
            curType = clsDef.superclass
            depth++
        }
        return null
    }

    fun resolveGenAiTargets(context: BytecodePatchContext): GenAiTargets {
        val grpcCandidates = mutableListOf<ClassDef>()
        context.classDefForEach { cls ->
            if (cls.methods.any { it.containsString(GENAI_GRPC_CLIENT_LOGGER) }) {
                grpcCandidates.add(cls)
            }
        }
        val grpcClassDef = grpcCandidates.firstOrNull { cls ->
            cls.methods.any { m ->
                m.parameterTypes.size == 4 &&
                    m.parameterTypes[0].toString() == CONTEXT_TYPE &&
                    m.parameterTypes[2].toString() == EDITOR_INFO_TYPE &&
                    m.hasWideLiteral(PROMPT_REQUEST_BITS)
            }
        } ?: throw PatchException("Could not locate GenAiGrpcClient class with PROMPT request method")

        val grpcClass = context.mutableClassDefBy(grpcClassDef.type)
        val implMethod = grpcClass.methods.firstOrNull { m ->
            m.parameterTypes.size == 4 &&
                m.parameterTypes[0].toString() == CONTEXT_TYPE &&
                m.parameterTypes[2].toString() == EDITOR_INFO_TYPE &&
                m.hasWideLiteral(PROMPT_REQUEST_BITS) &&
                m.implementation != null
        } ?: throw PatchException("Could not locate GenAiGrpcClient prompt implementation method")

        val publicPromptMethod = grpcClass.methods.firstOrNull { m ->
            !m.name.contains('$') &&
                !AccessFlags.PRIVATE.isSet(m.accessFlags) &&
                m.parameterTypes.size == 4 &&
                m.parameterTypes[0].toString() == CONTEXT_TYPE &&
                m.parameterTypes[1] == implMethod.parameterTypes[1] &&
                m.parameterTypes[2].toString() == EDITOR_INFO_TYPE &&
                m.parameterTypes[3] == implMethod.parameterTypes[3]
        } ?: implMethod

        val insns = implMethod.implementation!!.instructions.toList()
        val bitsIdx = insns.indexOfFirst { it.wideLiteralValue() == PROMPT_REQUEST_BITS }
        val protoType = (bitsIdx + 1..minOf(bitsIdx + 4, insns.lastIndex))
            .firstNotNullOfOrNull { idx ->
                val insn = insns[idx]
                if (insn.opcode == Opcode.IPUT_WIDE) {
                    (insn.ref<FieldReference>())?.definingClass
                } else {
                    null
                }
            } ?: throw PatchException("Could not resolve GenAi prompt proto type")

        val modelIputIdx = (bitsIdx + 1..minOf(insns.lastIndex, bitsIdx + 28))
            .firstOrNull { idx ->
                val insn = insns[idx]
                if (insn.opcode != Opcode.IPUT_OBJECT) return@firstOrNull false
                val field = insn.ref<FieldReference>() ?: return@firstOrNull false
                field.definingClass == protoType && field.type == STRING_TYPE
            }
        val modelReg = (modelIputIdx?.let { insns[it] } as? TwoRegisterInstruction)?.registerA
        val modelInsertIdx = if (modelIputIdx != null && modelReg != null) {
            findRequireNonNullBefore(insns, modelIputIdx, modelReg) ?: modelIputIdx
        } else {
            null
        }

        // 1. ImmutableList type (parameter 1) and static of(Object) method
        val listType = publicPromptMethod.parameterTypes[1].toString()
        val listClassDef = context.classDefByOrNull(listType)
            ?: throw PatchException("Could not resolve ImmutableList class $listType")
        val listOfMethod = listClassDef.methods.firstOrNull { m ->
            AccessFlags.STATIC.isSet(m.accessFlags) &&
                m.parameterTypes.map { it.toString() } == listOf("Ljava/lang/Object;") &&
                m.returnType == listType
        }?.name ?: throw PatchException("Could not resolve $listType.of(Object)")

        // 2. Response class (ovv) and fields (text:String, status:Enum)
        var responseType: String? = null
        for (insn in insns) {
            if (insn.opcode != Opcode.INVOKE_STATIC && insn.opcode != Opcode.INVOKE_STATIC_RANGE) continue
            val ref = insn.ref<MethodReference>() ?: continue
            if (ref.parameterTypes.isEmpty() &&
                !ref.definingClass.startsWith("Ljava/") &&
                ref.returnType.startsWith("L") &&
                ref.returnType != ref.definingClass
            ) {
                val candidateResponse = context.classDefByOrNull(ref.definingClass)
                val builderDef = context.classDefByOrNull(ref.returnType)
                if (builderDef?.methods?.any { it.parameterTypes.isEmpty() && it.returnType == ref.definingClass } == true &&
                    candidateResponse?.instanceFields?.any { f ->
                        val enumDef = context.classDefByOrNull(f.type)
                        enumDef?.superclass == "Ljava/lang/Enum;" &&
                            enumDef.containsString("NO_ERROR") &&
                            enumDef.containsString("NO_OR_EMPTY_RESPONSE")
                    } == true
                ) {
                    responseType = ref.definingClass
                    break
                }
            }
        }
        if (responseType == null) {
            context.classDefForEach { cls ->
                if (responseType != null) return@classDefForEach
                if (cls.containsString("text;image;index;score;typeOptional;sessionId;errorCode;modelVersion;textCitationInfo;engineType;isPersonalized")) {
                    responseType = cls.type
                }
            }
        }
        val resolvedResponseType = responseType
            ?: throw PatchException("Could not resolve GenAi response class")
        val responseClassDef = context.classDefByOrNull(resolvedResponseType)
            ?: throw PatchException("Missing response class definition $resolvedResponseType")

        val responseStatusField = responseClassDef.instanceFields.firstOrNull { f ->
            val enumDef = context.classDefByOrNull(f.type)
            enumDef?.superclass == "Ljava/lang/Enum;" &&
                enumDef.containsString("NO_ERROR") &&
                enumDef.containsString("NO_OR_EMPTY_RESPONSE")
        }?.name ?: throw PatchException("Could not resolve status enum field on $resolvedResponseType")

        val responseTextField = responseClassDef.instanceFields.firstOrNull { f ->
            f.type == STRING_TYPE
        }?.name ?: throw PatchException("Could not resolve text field on $resolvedResponseType")

        // 3. Message class (url) and static factory (String) -> url
        val messageType = insns.firstNotNullOfOrNull { insn ->
            if (insn.opcode != Opcode.INVOKE_VIRTUAL && insn.opcode != Opcode.INVOKE_VIRTUAL_RANGE) {
                return@firstNotNullOfOrNull null
            }
            val ref = insn.ref<MethodReference>() ?: return@firstNotNullOfOrNull null
            if (ref.parameterTypes.isEmpty() &&
                ref.returnType == STRING_TYPE &&
                !ref.definingClass.startsWith("Ljava/") &&
                ref.definingClass != grpcClass.type
            ) {
                ref.definingClass
            } else {
                null
            }
        } ?: throw PatchException("Could not resolve GenAi message class")

        val messageClassDef = context.classDefByOrNull(messageType)
            ?: throw PatchException("Missing message class definition $messageType")
        val messageTextFactory = messageClassDef.methods.firstOrNull { m ->
            AccessFlags.STATIC.isSet(m.accessFlags) &&
                m.parameterTypes.map { it.toString() } == listOf(STRING_TYPE) &&
                m.returnType == messageType
        }?.name ?: throw PatchException("Could not resolve $messageType text factory(String)")

        // 4. Metrics parameter from GenAiGrpcClient.<init>(qhw) and static getter qht.b() -> qhw
        val ctor = grpcClass.methods.firstOrNull { m ->
            m.name == "<init>" && m.parameterTypes.size == 1
        } ?: throw PatchException("Could not resolve GenAiGrpcClient.<init>(metrics)")
        val metricsType = ctor.parameterTypes[0].toString()

        var metricsSingletonClass: String? = null
        var metricsSingletonMethod: String? = null
        context.classDefForEach { cls ->
            if (metricsSingletonClass != null) return@classDefForEach
            if (cls.type.startsWith("Ldev/")) return@classDefForEach
            val getter = cls.methods.firstOrNull { m ->
                AccessFlags.STATIC.isSet(m.accessFlags) &&
                    AccessFlags.PUBLIC.isSet(m.accessFlags) &&
                    m.parameterTypes.isEmpty() &&
                    m.returnType == metricsType &&
                    m.implementation?.instructions?.any { insn ->
                        insn.opcode == Opcode.SGET_OBJECT &&
                            insn.ref<FieldReference>()?.let {
                                it.definingClass == metricsType &&
                                    it.type == "Ljava/util/concurrent/atomic/AtomicReference;"
                            } == true
                    } == true
            }
            if (getter != null) {
                metricsSingletonClass = cls.type
                metricsSingletonMethod = getter.name
            }
        }
        val resolvedMetricsSingletonClass = metricsSingletonClass
            ?: throw PatchException("Could not resolve metrics singleton getter for $metricsType")
        val resolvedMetricsSingletonMethod = metricsSingletonMethod!!

        // 5. Verify ConversationalRewritePrompterImpl.nativeParseResponseDrafts(String):[String
        val prompterDef = context.classDefByOrNull(CONVERSATIONAL_PROMPTER_TYPE)
            ?: throw PatchException("Missing $CONVERSATIONAL_PROMPTER_TYPE")
        val parseDraftsMethod = prompterDef.methods.firstOrNull { m ->
            AccessFlags.STATIC.isSet(m.accessFlags) &&
                m.name == NATIVE_PARSE_DRAFTS_METHOD &&
                m.parameterTypes.map { it.toString() } == listOf(STRING_TYPE) &&
                m.returnType == "[Ljava/lang/String;"
        }?.name ?: throw PatchException("Missing $NATIVE_PARSE_DRAFTS_METHOD")

        return GenAiTargets(
            grpcClientClass = grpcClass,
            promptMethod = publicPromptMethod,
            promptMethodName = publicPromptMethod.name,
            modelRegister = modelReg,
            modelInsertIndex = modelInsertIdx,
            metricsSingletonClass = descriptorToJavaName(resolvedMetricsSingletonClass),
            metricsSingletonMethod = resolvedMetricsSingletonMethod,
            messageClass = descriptorToJavaName(messageType),
            messageTextFactory = messageTextFactory,
            immutableListClass = descriptorToJavaName(listType),
            immutableListOfMethod = listOfMethod,
            responseClass = descriptorToJavaName(resolvedResponseType),
            responseTextField = responseTextField,
            responseStatusField = responseStatusField,
            nativePrompterClass = descriptorToJavaName(CONVERSATIONAL_PROMPTER_TYPE),
            nativeParseDraftsMethod = parseDraftsMethod,
        )
    }

    private fun findRequireNonNullBefore(
        insns: List<Instruction>,
        iputIdx: Int,
        targetReg: Int,
    ): Int? {
        for (idx in (iputIdx - 1) downTo maxOf(0, iputIdx - 10)) {
            val insn = insns[idx]
            if (insn.opcode != Opcode.INVOKE_STATIC && insn.opcode != Opcode.INVOKE_STATIC_RANGE) {
                continue
            }
            val ref = insn.ref<MethodReference>() ?: continue
            if (ref.name == "requireNonNull") {
                val argReg = (insn as? OneRegisterInstruction)?.registerA
                    ?: (insn as? com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction)?.registerC
                if (argReg == targetReg) {
                    return idx
                }
            }
        }
        return null
    }

    internal fun descriptorToJavaName(descriptor: String): String {
        require(descriptor.startsWith("L") && descriptor.endsWith(";")) {
            "Expected class descriptor, got $descriptor"
        }
        return descriptor.substring(1, descriptor.length - 1).replace('/', '.')
    }

    private fun BytecodePatchContext.classDefByOrNull(type: String): ClassDef? =
        runCatching { classDefBy(type) }.getOrNull()

    private fun ClassDef.containsString(needle: String): Boolean =
        methods.any { it.containsString(needle) }

    private fun Method.containsString(needle: String): Boolean =
        implementation?.instructions?.any {
            (it.ref<StringReference>())?.string == needle
        } == true

    private fun Method.hasWideLiteral(value: Long): Boolean =
        implementation?.instructions?.any { it.wideLiteralValue() == value } == true

    private fun Instruction.wideLiteralValue(): Long? = when (opcode) {
        Opcode.CONST_WIDE_16, Opcode.CONST_WIDE_32, Opcode.CONST_WIDE ->
            (this as? WideLiteralInstruction)?.wideLiteral
        else -> null
    }

    private inline fun <reified T> Instruction.ref(): T? =
        (this as? ReferenceInstruction)?.reference as? T
}
