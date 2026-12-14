package dev.ujhhgtg.wekit.features.items.moments

import android.content.ContentValues
import android.database.Cursor
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.Modifiers
import dev.ujhhgtg.reflekt.utils.isBuiltin
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.api.net.models.protobuf.SnsCommentActionProto
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.features.items.moments.AntiMomentCommentsDelete.INTERCEPTED_FLAG
import dev.ujhhgtg.wekit.features.items.moments.AntiMomentCommentsDelete.INTERCEPT_MARKER
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.reflection.BString
import dev.ujhhgtg.wekit.utils.reflection.StrArr
import dev.ujhhgtg.wekit.utils.reflection.bool
import dev.ujhhgtg.wekit.utils.reflection.int
import dev.ujhhgtg.wekit.utils.reflection.long
import dev.ujhhgtg.wekit.utils.reflection.void

object AntiMomentCommentsDelete : SwitchFeature(), IResolveDex {

    override val technicalId = "朋友圈评论防撤回"
    override val nameRes = R.string.feature_anti_moment_comments_delete_name
    override val categoryIds = listOf(FeatureCategoryIds.MOMENTS)
    override val descriptionRes = R.string.feature_anti_moment_comments_delete_description

    private const val TAG = "AntiMomentCommentsDelete"

    // Bit 8 (value 256) — unused by WeChat; persists the "intercepted" state in the DB.
    private const val INTERCEPTED_FLAG = 256

    private const val SNS_COMMENT = "SnsComment"

    // Share the same marker string as the moments-level feature.
    private val INTERCEPT_MARKER get() = AntiMomentsDelete.INTERCEPT_MARKER

    // ── dex matchers (reinforced with exact signatures for WeChat 8.0.81+) ──────

    // Safety-net: low-level SQL executor inside SnsSqliteDB (q2.B / q2.I)
    private val methodSnsSqliteDbExecSql1 by dexMethod {
        matcher {
            usingEqStrings("com.tencent.mm.plugin.sns.storage.SnsSqliteDB", "execSQL")
            paramTypes(BString, BString)
            returnType(bool)
        }
    }
    private val methodSnsSqliteDbExecSql2 by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("com.tencent.mm.plugin.sns.storage.SnsSqliteDB", "execSQL")
            paramCount = 3
            returnType(bool)
        }
    }

    // SnsCommentStorage.deleteComment(snsId, commentSvrId, type) -> w1.E1(long, long, int)
    private val methodSnsCommentStorageDeleteComment by dexMethod {
        matcher {
            usingEqStrings("deleteComment", "com.tencent.mm.plugin.sns.storage.SnsCommentStorage")
            paramTypes(long, long, int)
            returnType(bool)
        }
    }

    // SnsCommentStorage.deleteBySnsId(snsId) -> w1.x1(long)
    private val methodSnsCommentStorageDeleteCommentBySnsId by dexMethod {
        matcher {
            usingEqStrings("deleteBySnsId", "com.tencent.mm.plugin.sns.storage.SnsCommentStorage")
            paramTypes(long)
            returnType(bool)
        }
    }

    // SnsComment.setCommentDelFlag() -> v1.q0()
    private val methodSnsCommentSetCommentDelFlag by dexMethod {
        matcher {
            usingEqStrings("setCommentDelFlag", "com.tencent.mm.plugin.sns.storage.SnsComment")
            paramCount = 0
            returnType(void)
        }
    }

    // SnsComment.convertFrom(Cursor) -> v1.convertFrom(Cursor)
    private val methodSnsCommentConvertFromCursor by dexMethod {
        matcher {
            usingEqStrings("convertFrom", "com.tencent.mm.plugin.sns.storage.SnsComment")
            paramTypes(Cursor::class.java.name)
            returnType(void)
        }
    }

    // ── DB helpers ───────────────────────────────────────────────────────────────

    /**
     * Retrieves the el5.k0 / l75.k0 DB handle from a SnsCommentStorage instance.
     * w1 (SnsCommentStorage) holds it as the sole non-builtin final instance field.
     */
    private fun getSnsSqliteDb(param: HookParam): Any {
        return param.thisObject!!.reflekt().firstField {
            type { !it.isBuiltin }
            modifiers(Modifiers.FINAL)
        }.get()!!
    }

    /**
     * update(table, ContentValues, whereClause, whereArgs) — present in all known versions.
     * 8.0.72: y55.i0.e  |  8.0.74+: l75.k0.p  |  8.0.81: el5.k0.q
     */
    private fun updateRow(
        param: HookParam,
        table: String,
        values: ContentValues,
        whereClause: String,
        whereArgs: Array<String>,
    ): Int {
        return getSnsSqliteDb(param).reflekt().firstMethod {
            parameters(BString, ContentValues::class, BString, StrArr)
            returnType = int
        }.invoke(table, values, whereClause, whereArgs) as Int
    }

    /** el5.k0.C / l75.k0.B — raw query returning a Cursor */
    private fun rawQuery(
        param: HookParam,
        sql: String,
        args: Array<String>,
    ): Cursor {
        return getSnsSqliteDb(param).reflekt().firstMethod {
            parameters(BString, StrArr)
            returnType = Cursor::class
        }.invoke(sql, args) as Cursor
    }

    // ── hooks ────────────────────────────────────────────────────────────────────

    override fun onEnable() {
        // Safety net: block any raw DELETE SQL that bypasses the storage methods.
        listOf(
            methodSnsSqliteDbExecSql1,
            methodSnsSqliteDbExecSql2
        ).forEach {
            if (it.isPlaceholder) return@forEach
            it.hookBefore {
                val table = args.getOrNull(0) as? String ?: return@hookBefore
                val sql = args.getOrNull(1) as? String ?: return@hookBefore
                if (table == SNS_COMMENT && sql.lowercase().contains("delete from")) {
                    result = false
                }
            }
        }

        // Block WeChat's own in-memory soft-delete bit so the object stays "live".
        methodSnsCommentSetCommentDelFlag.hookBefore {
            result = null
        }

        // Rescue comments that were soft-deleted before the module was active.
        methodSnsCommentConvertFromCursor.hookAfter {
            val flagField = thisObject!!.reflekt().firstField {
                name = "field_commentflag"
                superclass()
            }
            val flag = flagField.get() as? Int ?: return@hookAfter

            // Bit 0 = WeChat's own delete marker; bit 8 = our INTERCEPTED_FLAG.
            if (flag and 1 == 0) return@hookAfter

            flagField.set(flag and 1.inv() or INTERCEPTED_FLAG)

            val bufField = thisObject!!.reflekt().firstField {
                name = "field_curActionBuf"
                superclass()
            }
            val buf = bufField.get() as? ByteArray ?: return@hookAfter
            bufField.set(injectMarkerIntoBuf(buf))
        }

        // deleteComment(snsId: Long, commentSvrId: Long, type: Int) — single comment
        methodSnsCommentStorageDeleteComment.hookBefore {
            val snsId = args[0] as Long
            val commentSvrId = args[1] as Long
            markAndBlockDelete(
                param = this,
                whereClause = "snsID = ? AND commentSvrID = ?",
                whereArgs = arrayOf(snsId.toString(), commentSvrId.toString()),
            )
        }

        // deleteBySnsId(snsId: Long) — all comments on a moment
        methodSnsCommentStorageDeleteCommentBySnsId.hookBefore {
            val snsId = args[0] as Long
            markAndBlockDelete(
                param = this,
                whereClause = "snsID = ?",
                whereArgs = arrayOf(snsId.toString()),
            )
        }
    }

    // ── core logic ───────────────────────────────────────────────────────────────

    private fun markAndBlockDelete(
        param: HookParam,
        whereClause: String,
        whereArgs: Array<String>,
    ) {
        WeLogger.i(TAG, "intercepted delete: $whereClause / ${whereArgs.toList()}")
        try {
            val cursor = rawQuery(
                param,
                "SELECT rowid, curActionBuf, commentflag FROM $SNS_COMMENT WHERE $whereClause",
                whereArgs,
            )
            cursor.use { cursor ->
                while (cursor.moveToNext()) {
                    val rowId = cursor.getLong(0)
                    val actionBuf = cursor.getBlob(1)
                    val currentFlag = cursor.getInt(2)

                    if (currentFlag and INTERCEPTED_FLAG != 0) continue

                    val newFlag = currentFlag or INTERCEPTED_FLAG
                    val newBuf = injectMarkerIntoBuf(actionBuf)

                    val cv = ContentValues().apply {
                        put("curActionBuf", newBuf)
                        put("commentflag", newFlag)
                    }
                    updateRow(param, SNS_COMMENT, cv, "rowid = ?", arrayOf(rowId.toString()))
                }
            }
        } catch (e: Exception) {
            WeLogger.e(TAG, "markAndBlockDelete failed", e)
        }
        param.result = true
    }

    private fun injectMarkerIntoBuf(buf: ByteArray?): ByteArray {
        if (buf == null || buf.isEmpty()) return buf ?: ByteArray(0)
        return try {
            val proto = SnsCommentActionProto.decode(buf)
            val content = proto.content
                ?: return buf
            if (content.contains(INTERCEPT_MARKER)) return buf
            proto.copy(content = "$INTERCEPT_MARKER $content")
                .encode()
                .takeIf { it.isNotEmpty() } ?: buf
        } catch (e: Exception) {
            WeLogger.e(TAG, "injectMarkerIntoBuf failed", e)
            buf
        }
    }
}
