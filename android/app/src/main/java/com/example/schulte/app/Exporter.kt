package com.example.schulte.app

import android.app.Activity
import android.content.Intent
import android.net.Uri

/**
 * 成绩的导出与分享。
 *
 * 两条路径，都**不需要任何存储权限**：
 *
 *  * 分享：`ACTION_SEND` + `text/plain`，把一段可读文本交给系统分享面板。
 *  * 导出：`ACTION_CREATE_DOCUMENT`（SAF），让用户自己选保存位置，我们再往
 *    返回的 URI 里写。这比自己拼路径好——不碰权限、不污染公共目录、用户完全可控。
 *
 * 刻意不用 FileProvider：那需要在清单里注册 provider 和 paths.xml，只为传一个
 * 文本文件不值当；而且 SAF 让用户能选到任何云盘/文件管理器。
 */
object Exporter {

    /** 导出请求码，宿主在 onActivityResult 里比对。 */
    const val REQUEST_CREATE_DOCUMENT = 1001

    /** 导入请求码。与导出分开，因为回来时要做的动作完全不同。 */
    const val REQUEST_OPEN_DOCUMENT = 1002

    /** 拉起系统分享面板分享一段文本。 */
    fun share(activity: Activity, subject: String, text: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, text)
            }
            activity.startActivity(Intent.createChooser(send, subject))
        } catch (_: Exception) {
            // 没有可分享的应用时什么都不做，不能因为分享失败崩掉。
        }
    }

    /**
     * 让用户选择保存位置。
     *
     * 真正的写入发生在 [writeToUri]：`startActivityForResult` 返回后由宿主调用。
     */
    fun createDocument(
        activity: Activity,
        fileName: String,
        mimeType: String,
        requestCode: Int = REQUEST_CREATE_DOCUMENT,
    ) {
        try {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
                putExtra(Intent.EXTRA_TITLE, fileName)
            }
            activity.startActivityForResult(intent, requestCode)
        } catch (_: Exception) {
        }
    }

    /**
     * 让用户选一个 CSV 文件来导入。
     *
     * 用 `ACTION_OPEN_DOCUMENT` 而不是 `ACTION_GET_CONTENT`：前者给的是持久的
     * 文档 URI，且明确支持 `CATEGORY_OPENABLE`，不需要任何存储权限。
     *
     * MIME 用 `text` 前缀而不是精确的 csv：不少文件管理器把 .csv 报成
     * `application/vnd.ms-excel` 或 `application/octet-stream`，写死 csv 会让
     * 用户在自家文件里根本选不到那个文件。
     */
    fun openDocument(
        activity: Activity,
        mimeType: String = "text/*",
        requestCode: Int = REQUEST_OPEN_DOCUMENT,
    ) {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/csv", "*/*"))
            }
            activity.startActivityForResult(intent, requestCode)
        } catch (_: Exception) {
        }
    }

    /**
     * 读取用户选定的文本文件。
     *
     * 加 8 MiB 上限：成绩 CSV 顶多几十 KB，选错成一个大文件时不应该把内存吃光。
     * 返回 null 表示读不出来（URI 失效、权限被回收、编码炸了）。
     */
    fun readTextFromUri(activity: Activity, uri: Uri, limitBytes: Int = 8 * 1024 * 1024): String? = try {
        activity.contentResolver.openInputStream(uri)?.use { stream ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            var overflow = false
            while (true) {
                val n = stream.read(chunk)
                if (n <= 0) break
                total += n
                if (total > limitBytes) {
                    overflow = true
                    break
                }
                buf.write(chunk, 0, n)
            }
            if (overflow) null else String(buf.toByteArray(), Charsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }

    /** 把文本写进用户选定的 URI。返回是否成功。 */
    fun writeToUri(activity: Activity, uri: Uri, text: String): Boolean = try {
        activity.contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.flush()
        } != null
    } catch (_: Exception) {
        false
    }

    /** 默认文件名：`schulte-20261206-0115.csv`。 */
    fun defaultFileName(prefix: String, extension: String): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(java.util.Date())
        return "$prefix-$stamp.$extension"
    }
}
