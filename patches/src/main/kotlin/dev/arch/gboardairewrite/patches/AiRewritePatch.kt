package dev.arch.gboardairewrite.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod

internal const val GBOARD_PACKAGE = "com.google.android.inputmethod.latin"
internal const val VERIFIED_GBOARD_18_8_3_VERSION = "18.8.3.1022711984-release-arm64-v8a"
internal val COMPATIBILITY_GBOARD = Compatibility(
    name = "Gboard",
    packageName = GBOARD_PACKAGE,
    appIconColor = 0x1A73E8,
    targets = listOf(
        AppTarget(
            version = VERIFIED_GBOARD_18_8_3_VERSION,
            isExperimental = false,
            description = "Verified target (stacks cleanly with Gboard-patches and Rambler Enhancements).",
        ),
    ),
)

private const val DYNAMIC_CONFIG_TYPE = "Ldev/arch/gboardairewrite/AiRewriteDynamicConfig;"
private const val SESSION_MANAGER_TYPE = "Ldev/arch/gboardairewrite/AiRewriteSessionManager;"
private const val EDITOR_INFO_TYPE = "Landroid/view/inputmethod/EditorInfo;"

@Suppress("unused")
val oneTapAiRewritePatch = bytecodePatch(
    name = "One-Tap AI Rewrite Button",
    description = "Adds a permanent ✨ AI Rewrite button beside Gboard's microphone icon that reads the current text, invokes Google's native AI Rewrite backend with your saved British English (or custom) prompt, and replaces the text in one tap.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)
    extendWith("extensions/gboard-ai-rewrite.rve")

    execute {
        val imeTargets = AiRewriteDynamicResolver.resolveImeLifecycleTargets(this)
        val genAiTargets = AiRewriteDynamicResolver.resolveGenAiTargets(this)

        installImeLifecycleHooks(imeTargets)
        rewriteDynamicConfigClinit(genAiTargets)
    }
}

private fun installImeLifecycleHooks(targets: ImeLifecycleTargets) {
    val startView = targets.onStartInputView
    val origHelperName = "aiRewrite\$origOnStartInputView"
    if (targets.imeClass.methods.none { it.name == origHelperName }) {
        wrapInstanceMethod(
            owner = targets.imeClass,
            original = startView,
            helperName = origHelperName,
            wrapperRegisters = 4,
            wrapperBody = """
                invoke-direct {p0, p1, p2}, ${targets.imeClass.type}->$origHelperName(${EDITOR_INFO_TYPE}Z)V
                invoke-static {p0, p1}, $SESSION_MANAGER_TYPE->onStartInputView(Ljava/lang/Object;$EDITOR_INFO_TYPE)V
                return-void
            """.trimIndent(),
        )
    }

    prependVoidCallIfMissing(
        targets.onStartInput,
        SESSION_MANAGER_TYPE,
        "onInputChanged",
    )
    prependVoidCallIfMissing(
        targets.onFinishInputView,
        SESSION_MANAGER_TYPE,
        "onInputEnded",
    )
    prependVoidCallIfMissing(
        targets.onFinishInput,
        SESSION_MANAGER_TYPE,
        "onInputEnded",
    )
    prependVoidCallIfMissing(
        targets.onWindowHidden,
        SESSION_MANAGER_TYPE,
        "onInputEnded",
    )

    val destroyInsns = targets.onDestroy.implementation?.instructions.orEmpty()
    val hasDestroyHook = destroyInsns.any { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        ref?.definingClass == SESSION_MANAGER_TYPE && ref.name == "onServiceDestroyed"
    }
    if (!hasDestroyHook) {
        targets.onDestroy.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $SESSION_MANAGER_TYPE->onServiceDestroyed(Ljava/lang/Object;)V",
        )
    }
}

private fun prependVoidCallIfMissing(
    method: MutableMethod,
    ownerType: String,
    methodName: String,
) {
    val insns = method.implementation?.instructions.orEmpty()
    val alreadyHooked = insns.any { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        ref?.definingClass == ownerType && ref.name == methodName
    }
    if (!alreadyHooked) {
        method.addInstructions(
            0,
            "invoke-static {}, $ownerType->$methodName()V",
        )
    }
}

private fun wrapInstanceMethod(
    owner: MutableClass,
    original: MutableMethod,
    helperName: String,
    wrapperRegisters: Int,
    wrapperBody: String,
) {
    val origImpl = original.implementation
        ?: throw PatchException("Cannot wrap abstract method ${owner.type}->${original.name}")
    val helper = ImmutableMethod(
        owner.type,
        helperName,
        original.parameters,
        original.returnType,
        AccessFlags.PRIVATE.value or AccessFlags.FINAL.value,
        emptySet(),
        emptySet(),
        origImpl,
    ).toMutable()
    val wrapper = ImmutableMethod(
        owner.type,
        original.name,
        original.parameters,
        original.returnType,
        original.accessFlags,
        original.annotations,
        original.hiddenApiRestrictions,
        MutableMethodImplementation(wrapperRegisters),
    ).toMutable()
    wrapper.addInstructions(0, wrapperBody)
    owner.methods.remove(original)
    owner.methods.add(helper)
    owner.methods.add(wrapper)
}

context(context: BytecodePatchContext)
private fun rewriteDynamicConfigClinit(targets: GenAiTargets) {
    val configClass = runCatching { context.mutableClassDefBy(DYNAMIC_CONFIG_TYPE) }.getOrNull()
        ?: throw PatchException("Missing $DYNAMIC_CONFIG_TYPE in extension")

    configClass.methods.removeAll { it.name == "<clinit>" }
    val clinit = ImmutableMethod(
        configClass.type,
        "<clinit>",
        emptyList(),
        "V",
        AccessFlags.STATIC.value or AccessFlags.CONSTRUCTOR.value,
        emptySet(),
        emptySet(),
        MutableMethodImplementation(2),
    ).toMutable()

    val sb = StringBuilder()
    fun putStr(fieldName: String, value: String) {
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        sb.appendLine("const-string v0, \"$escaped\"")
        sb.appendLine("sput-object v0, $DYNAMIC_CONFIG_TYPE->$fieldName:Ljava/lang/String;")
    }

    putStr("GENAI_GRPC_CLIENT_CLASS", AiRewriteDynamicResolver.descriptorToJavaName(targets.grpcClientClass.type))
    putStr("GENAI_CLIENT_PROMPT_METHOD", targets.promptMethodName)
    putStr("METRICS_SINGLETON_CLASS", targets.metricsSingletonClass)
    putStr("METRICS_SINGLETON_METHOD", targets.metricsSingletonMethod)
    putStr("GENAI_MESSAGE_CLASS", targets.messageClass)
    putStr("GENAI_MESSAGE_TEXT_FACTORY", targets.messageTextFactory)
    putStr("IMMUTABLE_LIST_CLASS", targets.immutableListClass)
    putStr("IMMUTABLE_LIST_OF_METHOD", targets.immutableListOfMethod)
    putStr("RESPONSE_CLASS", targets.responseClass)
    putStr("RESPONSE_TEXT_FIELD", targets.responseTextField)
    putStr("RESPONSE_STATUS_FIELD", targets.responseStatusField)
    putStr("NATIVE_PROMPTER_CLASS", targets.nativePrompterClass)
    putStr("NATIVE_PARSE_DRAFTS_METHOD", targets.nativeParseDraftsMethod)
    sb.appendLine("return-void")

    clinit.addInstructions(0, sb.toString().trimIndent())
    configClass.methods.add(clinit)
}
