package com.example.modularwebview

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

class MainActivity : AppCompatActivity() {

    private var server: ModuleServer? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Внешняя папка для добавления модулей:
        // /sdcard/Android/data/com.example.modularwebview/files/modules
        val modulesDir = File(getExternalFilesDir(null), "modules").apply {
            if (!exists()) mkdirs()
        }

        // Создаем один демо-модуль при первом запуске, чтобы меню не было пустым
        createDemoModuleIfEmpty(modulesDir)

        server = ModuleServer(8080, this, modulesDir).apply { start() }

        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // Разрешаем загрузку локальных файлов из assets и external storage через WebView
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            // ИСПРАВЛЕНО: добавлен порт 8080
            loadUrl("http://127.0.0.1:8080")
        }
        setContentView(webView)
    }

    override fun onDestroy() {
        server?.stop()
        super.onDestroy()
    }

    private fun createDemoModuleIfEmpty(modulesDir: File) {
        if (modulesDir.listFiles().isNullOrEmpty()) {
            val demoDir = File(modulesDir, "demo_module").apply { mkdirs() }
            File(demoDir, "manifest.json").writeText("""
                {
                  "title": "Демо-модуль",
                  "description": "Тестовый модуль из внешней памяти устройства",
                  "entry": "main.js"
                }
            """.trimIndent())
            File(demoDir, "main.js").writeText("""
                export function mount(container) {
                    container.innerHTML = '<canvas id="c" width="800" height="450" style="border:1px solid #888"></canvas>';
                    const ctx = document.getElementById('c').getContext('2d');
                    ctx.fillStyle = '#4CAF50';
                    ctx.fillRect(100, 100, 200, 150);
                }
            """.trimIndent())
        }
    }

    class ModuleServer(
        port: Int,
        private val context: Context,
        private val modulesDir: File
    ) : NanoHTTPD(port) {

        override fun serve(session: IHTTPSession): Response {
            val uri = session.uri

            // 1. API: Сканирование папок с модулями
            if (uri == "/api/modules") {
                val result = JSONArray()
                modulesDir.listFiles { file -> file.isDirectory }?.forEach { dir ->
                    val manifestFile = File(dir, "manifest.json")
                    val item = if (manifestFile.exists()) {
                        try {
                            JSONObject(manifestFile.readText())
                        } catch (e: Exception) {
                            JSONObject().put("title", dir.name)
                        }
                    } else {
                        val firstJs = dir.listFiles { f -> f.extension == "js" }?.firstOrNull()?.name
                        JSONObject()
                            .put("title", dir.name)
                            .put("entry", firstJs ?: "main.js")
                    }
                    item.put("id", dir.name)
                    result.put(item)
                }
                return newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json; charset=utf-8",
                    result.toString()
                )
            }

            // 2. Отдача файлов из внешней папки /modules/<id>/<file>
            if (uri.startsWith("/modules/")) {
                val relativePath = uri.removePrefix("/modules/")
                val targetFile = File(modulesDir, relativePath)
                if (targetFile.exists() && targetFile.isFile) {
                    return newChunkedResponse(
                        Response.Status.OK,
                        getMimeType(targetFile.extension),
                        FileInputStream(targetFile)
                    )
                }
                return newFixedLengthResponse(
                    Response.Status.NOT_FOUND,
                    MIME_PLAINTEXT,
                    "Module file not found"
                )
            }

            // 3. Отдача интерфейса оболочки из assets/ внутри APK
            val assetPath = if (uri == "/") "index.html" else uri.removePrefix("/")
            return try {
                val inputStream = context.assets.open(assetPath)
                val ext = assetPath.substringAfterLast('.', "")
                newChunkedResponse(Response.Status.OK, getMimeType(ext), inputStream)
            } catch (e: Exception) {
                newFixedLengthResponse(
                    Response.Status.NOT_FOUND,
                    MIME_PLAINTEXT,
                    "Asset not found"
                )
            }
        }

        private fun getMimeType(ext: String): String = when (ext.lowercase()) {
            "html" -> "text/html; charset=utf-8"
            "js", "mjs" -> "application/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "svg" -> "image/svg+xml"
            else -> "application/octet-stream"
        }
    }
}
