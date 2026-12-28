package dev.ujhhgtg.wekit.features.items.chat

import android.view.View
import android.widget.FrameLayout
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.DexMethodDelegate
import dev.ujhhgtg.wekit.dexkit.IResolveDex
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.WeLogger
import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Field
import java.util.WeakHashMap

object AutoSelectLivePhotoOnSend : SwitchFeature(), IResolveDex {

    private const val TAG = "AutoSelectLivePhoto"

    override val technicalId = "自动勾选实况照片"
    override val nameRes = R.string.feature_auto_select_live_photo_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_auto_select_live_photo_description

    private val methodRefreshLivePhotoBtn by DexMethodDelegate("methodRefreshLivePhotoBtn")

    /** 主线程访问，无需加锁；记录每个实例最近已自动勾选过的 mediaId */
    private val lastClickedMediaId = WeakHashMap<Any, String>()

    private var cachedBtnField: Field? = null
    private var cachedMediaIdField: Field? = null

    override fun resolveDex(dexKit: DexKitBridge) {
        methodRefreshLivePhotoBtn.find(dexKit) {
            matcher {
                declaredClass {
                    usingStrings("MicroMsg.LocalMediaPreviewLivePhoto")
                }
                paramCount = 0
                returnType = "void"
                addInvoke { name = "setSelected" }
                addInvoke { name = "setContentDescription" }
            }
        }
    }

    override fun onEnable() {
        runCatching {
            val method = methodRefreshLivePhotoBtn.method
            val yClass = method.declaringClass

            // 动态查找 FrameLayout 按钮字段（排除外层容器 c，取第一个被点击/选中的 FrameLayout）
            val frameFields = yClass.declaredFields
                .filter { it.type == FrameLayout::class.java }
                .onEach { it.isAccessible = true }
            val mediaIdField = cachedMediaIdField ?: yClass.declaredFields
                .firstOrNull { it.type == String::class.java }
                ?.apply { isAccessible = true }
                ?.also { cachedMediaIdField = it }
                ?: return@runCatching

            method.hookAfter {
                val instance = thisObject ?: return@hookAfter
                // 运行时确定按钮字段 d（外层容器 c 没有 clickable=true，实况按钮 d 有）
                val btnField = cachedBtnField ?: frameFields.firstOrNull { f ->
                    val v = f.get(instance) as? FrameLayout
                    v != null && v.isClickable
                }?.also { cachedBtnField = it } ?: return@hookAfter

                val btn = btnField.get(instance) as? FrameLayout ?: return@hookAfter
                if (btn.visibility != View.VISIBLE || !btn.isEnabled || !btn.isClickable || btn.isSelected) {
                    return@hookAfter
                }

                val mediaId = mediaIdField.get(instance) as? String ?: return@hookAfter
                if (mediaId.isEmpty() || lastClickedMediaId[instance] == mediaId) {
                    return@hookAfter
                }

                lastClickedMediaId[instance] = mediaId
                btn.post {
                    if (btn.visibility == View.VISIBLE && btn.isEnabled && btn.isClickable && !btn.isSelected) {
                        btn.performClick()
                        WeLogger.i(TAG, "已自动勾选「实况」: mediaId=$mediaId")
                    }
                }
            }
        }.onFailure {
            WeLogger.w(TAG, "Hook LivePhotoLayer 失败", it)
        }
    }

    override fun onDisable() {
        lastClickedMediaId.clear()
        cachedBtnField = null
        cachedMediaIdField = null
    }
}
