package dev.ujhhgtg.wekit.utils.fs

import android.os.Environment
import dev.ujhhgtg.wekit.BuildConfig
import dev.ujhhgtg.wekit.constants.PackageNames
import dev.ujhhgtg.wekit.utils.HostInfo
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.div

object KnownPaths {

    private val UUID_DIR_REGEX = Regex(
        "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
    )

    // 低特征标记文件，用来识别本模块创建的 UUID 目录，防止误撞微信自带的 UUID 目录
    private const val DIR_MARKER = ".nomedia"

    // 跨进程初始化锁文件（仅在首次创建 UUID 目录时使用，用完不留模块特征名）
    private const val INIT_LOCK_FILE = ".fs_lock"

    val internalStorage: Path by lazy {
        Environment.getExternalStorageDirectory().asPath
    }

    private val legacyModuleData: Path by lazy {
        internalStorage / "Android" / "data" /
            runCatching { HostInfo.packageName }.getOrDefault(PackageNames.WECHAT) /
            BuildConfig.TAG
    }

    private val legacyModuleCache: Path by lazy {
        internalStorage / "Android" / "data" /
            runCatching { HostInfo.packageName }.getOrDefault(PackageNames.WECHAT) /
            "cache" / BuildConfig.TAG
    }

    private fun findExistingUuidDir(noBackupDir: Path): Path? {
        return runCatching {
            Files.list(noBackupDir).use { stream ->
                stream
                    .filter { Files.isDirectory(it) && UUID_DIR_REGEX.matches(it.fileName.toString()) }
                    .filter { Files.exists(it.resolve(DIR_MARKER)) }
                    .findFirst()
                    .orElse(null)
            }
        }.getOrNull()
    }

    private fun migrateLegacyDirectory(src: Path, dst: Path) {
        if (!Files.exists(src) || !Files.isDirectory(src)) return
        runCatching {
            Files.walk(src).use { stream ->
                stream.forEach { sourcePath ->
                    val relative = src.relativize(sourcePath)
                    val targetPath = dst.resolve(relative)
                    if (Files.isDirectory(sourcePath)) {
                        Files.createDirectories(targetPath)
                    } else if (!Files.exists(targetPath)) {
                        Files.createDirectories(targetPath.parent)
                        runCatching {
                            Files.move(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING)
                        }.onFailure {
                            Files.copy(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                }
            }
            // 迁移完成后清理旧目录（从深到浅删除空目录/残留文件）
            Files.walk(src).use { stream ->
                stream.sorted(Comparator.reverseOrder())
                    .forEach { runCatching { Files.deleteIfExists(it) } }
            }
        }
    }

    private fun resolveStealthModuleData(): Path {
        val noBackupDir = HostInfo.application.noBackupFilesDir.asPath
        if (!Files.exists(noBackupDir)) {
            Files.createDirectories(noBackupDir)
        }

        // 快速路径：已存在则直接复用，无锁零开销
        findExistingUuidDir(noBackupDir)?.let { return it }

        // 慢速路径：加跨进程文件锁，防止 MAIN / APPBRAND / PUSH 并发各自创建 UUID 目录
        val lockFile = noBackupDir.resolve(INIT_LOCK_FILE).toFile()
        return runCatching {
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.lock().use {
                    // 双重检查
                    findExistingUuidDir(noBackupDir)?.let { return@use it }

                    val newDir = noBackupDir.resolve(UUID.randomUUID().toString())
                    Files.createDirectories(newDir)
                    runCatching { Files.createFile(newDir.resolve(DIR_MARKER)) }

                    // 自动迁移旧的 /sdcard/Android/data/.../<BuildConfig.TAG> 数据
                    migrateLegacyDirectory(legacyModuleData, newDir)

                    // 同步迁移旧缓存到 newDir/cache
                    val newCacheDir = newDir.resolve("cache")
                    Files.createDirectories(newCacheDir)
                    migrateLegacyDirectory(legacyModuleCache, newCacheDir)

                    newDir
                }
            }
        }.getOrElse {
            // 极端情况下锁不可用，退回直接查找或创建
            findExistingUuidDir(noBackupDir) ?: noBackupDir.resolve(UUID.randomUUID().toString()).also {
                Files.createDirectories(it)
                runCatching { Files.createFile(it.resolve(DIR_MARKER)) }
            }
        }
    }

    val moduleData: Path by lazy {
        resolveStealthModuleData().createDirsSafe()
    }

    val codeCacheDir: Path by lazy {
        HostInfo.application.codeCacheDir.asPath
    }

    val moduleCache: Path by lazy {
        (moduleData / "cache").createDirsSafe()
    }

    val moduleAssets: Path by lazy {
        (moduleData / "assets").createDirsSafe()
    }

    val userAssets: Path by lazy {
        (moduleAssets / "user").createDirsSafe()
    }

    val downloads by lazy {
        (Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).toPath() / BuildConfig.TAG)
            .createDirsSafe()
    }
}
