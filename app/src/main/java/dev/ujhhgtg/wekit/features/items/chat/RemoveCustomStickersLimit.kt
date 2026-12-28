package dev.ujhhgtg.wekit.features.items.chat

import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.data
import dev.ujhhgtg.wekit.dexkit.dsl.dexClass
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.reflection.int
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

object RemoveCustomStickersLimit : SwitchFeature(), IResolveDex {

    override val technicalId = "解除单个表情数量上限"
    override val nameRes = R.string.feature_remove_custom_stickers_limit_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_remove_custom_stickers_limit_description

    private val methodGetCustomEmojiMaxSize by dexMethod {
        matcher {
            usingEqStrings("CustomEmojiMaxSize")
            returnType(int)
            paramCount(0)
            modifiers = Modifier.STATIC
        }
    }

    private val methodComputeEmojiStorageState by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.EmojiStorageState", "normal_custom_size")
            returnType(Void.TYPE)
            paramCount(1)
        }
    }

    private val classMmkv by dexClass {
        matcher {
            usingEqStrings("MicroMsg.MultiProcessMMKV", "getMMKV name is illegal")
        }
    }

    private val methodGetMmkv by dexMethod {
        matcher {
            declaredClass(classMmkv.data.name)
            usingEqStrings("MicroMsg.MultiProcessMMKV", "getMMKV name is illegal")
        }
    }

    private val classCgiBack by dexClass {
        matcher {
            usingEqStrings("CgiBack{errType=")
        }
    }

    private val methodCreateCgiBack by dexMethod {
        matcher {
            declaredClass(classCgiBack.data.name)
            modifiers = Modifier.STATIC
            paramCount(6)
            returnType(classCgiBack.data.name)
        }
    }

    private val methodAddEmojiOnSceneEnd by dexMethod {
        matcher {
            usingEqStrings("CgiBackupEmojiOperate onResult: errType=")
        }
    }

    private val methodNetSceneBackupEmojiOperateOnGYNetEnd by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.emoji.NetSceneBackupEmojiOperate", "errType:%d, errCode:%d")
            name = "onGYNetEnd"
        }
    }

    private val methodChattingUiEmoji by dexMethod {
        matcher {
            usingEqStrings("addToCustom. over max size.")
        }
    }

    // WeChat 8.0.82: j5.sk(Context, String, String, int, boolean) (reduced from 6 to 5 params)
    private val methodConditionallyShowDialog by dexMethod {
        matcher {
            declaredClass {
                usingEqStrings("uninstallEmoticon Failed to send net scene: ")
            }
            returnType = "boolean"
            paramTypes(
                "android.content.Context",
                "java.lang.String",
                "java.lang.String",
                "int",
                "boolean",
            )
            usingNumbers(1000000)
        }
    }

    // 懒缓存反射字段与方法，避免高频回调重复扫描类结构与分配对象
    private val cgiBackIntFields: List<Field> by lazy {
        classCgiBack.clazz.declaredFields.filter { field ->
            field.type == Int::class.javaPrimitiveType && !Modifier.isStatic(field.modifiers)
        }.onEach { it.isAccessible = true }
    }

    @Volatile
    private var cachedPutBooleanMethod: Method? = null

    private fun clearCgiBackError(target: Any) {
        val fields = cgiBackIntFields
        for (i in fields.indices) {
            val field = fields[i]
            if (field.getInt(target) == -434) {
                field.setInt(target, 0)
            }
        }
    }

    private fun putCustomFullFalseInMmkv() {
        try {
            val mmkv = methodGetMmkv.method.invoke(null, "emoji_stg", 2, null) ?: return
            val putBoolean = cachedPutBooleanMethod ?: mmkv.javaClass.getMethod(
                "putBoolean",
                String::class.java,
                Boolean::class.javaPrimitiveType,
            ).also { cachedPutBooleanMethod = it }
            putBoolean.invoke(mmkv, "custom_full", java.lang.Boolean.FALSE)
        } catch (_: Throwable) {
        }
    }

    override fun onEnable() {
        methodGetCustomEmojiMaxSize.hookBefore {
            result = Int.MAX_VALUE
        }

        methodCreateCgiBack.hookBefore {
            if (args[1] as? Int == -434) {
                args[0] = 0
                args[1] = 0
                args[2] = ""
            }
        }

        methodCreateCgiBack.hookAfter {
            val res = result ?: return@hookAfter
            clearCgiBackError(res)
        }

        methodAddEmojiOnSceneEnd.hookBefore {
            val resp = args[0] ?: return@hookBefore
            clearCgiBackError(resp)
        }

        methodNetSceneBackupEmojiOperateOnGYNetEnd.hookBefore {
            if (args[2] as? Int == -434) {
                args[1] = 0
                args[2] = 0
            }
        }

        val mmkvSyncBefore: dev.ujhhgtg.wekit.utils.HookParam.() -> Unit = {
            putCustomFullFalseInMmkv()
        }
        val mmkvSyncAfter: dev.ujhhgtg.wekit.utils.HookParam.() -> Unit = {
            putCustomFullFalseInMmkv()
        }

        listOf(
            methodComputeEmojiStorageState,
            methodChattingUiEmoji,
            methodConditionallyShowDialog,
        ).forEach {
            it.hookBefore(action = mmkvSyncBefore)
            it.hookAfter(action = mmkvSyncAfter)
        }
    }
}
