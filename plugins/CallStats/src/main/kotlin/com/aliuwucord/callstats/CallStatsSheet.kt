package com.aliuwucord.callstats

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import com.aliucord.Utils
import com.aliucord.widgets.BottomSheet
import com.google.android.material.button.MaterialButton
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.roundToInt

class CallStatsSheet(
    private val context: Context,
    private val name: String,
) : BottomSheet() {
    var onRescan: (() -> Unit)? = null

    private var controller: ScanController? = null
    private var pending: (() -> Unit)? = null
    private var dismissed = false
    private var lastData: CallStatsData? = null

    private var progressLabel: TextView? = null
    private var progressBar: ProgressBar? = null

    private val primary = Color.parseColor("#F2F3F5")
    private val muted = Color.parseColor("#B5BAC1")
    private val brand = Color.parseColor("#5865F2")
    private val dividerColor = Color.parseColor("#2B2D31")

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setPadding(dp(16))
        pending?.invoke()
        pending = null
    }

    override fun onDestroy() {
        dismissed = true
        controller?.cancelled = true
        super.onDestroy()
    }

    fun attach(controller: ScanController) {
        this.controller = controller
    }

    fun showProgress(line: String, percent: Int?) = post { renderProgress(line, percent) }

    fun showResult(data: CallStatsData?, fetched: Int, fromCache: Int) =
        post { renderResult(data, fetched, fromCache) }

    fun showError(message: String) = post { renderError(message) }

    private fun post(block: () -> Unit) {
        Utils.mainThread.post {
            if (dismissed) return@post
            if (isAdded && view != null) {
                block()
            } else {
                pending = block
            }
        }
    }

    private fun renderProgress(line: String, percent: Int?) {
        val root = getLinearLayout()
        val label = progressLabel
        val bar = progressBar
        if (label != null && bar != null && label.parent === root) {
            label.text = line
            updateBar(bar, percent)
            return
        }

        root.removeAllViews()
        progressLabel = null
        progressBar = null
        root.addView(textView("Call stats", 18f, bold = true, color = primary))
        addSubtitle(root)

        val newLabel = textView(line, 13f, color = muted).apply {
            setPadding(0, dp(14), 0, dp(10))
        }
        root.addView(newLabel)

        val newBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        updateBar(newBar, percent)
        root.addView(
            newBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)),
        )

        progressLabel = newLabel
        progressBar = newBar
    }

    private fun updateBar(bar: ProgressBar, percent: Int?) {
        if (percent == null) {
            if (!bar.isIndeterminate) bar.isIndeterminate = true
            return
        }
        if (bar.isIndeterminate) bar.isIndeterminate = false
        val value = percent.coerceIn(0, 100)
        if (Build.VERSION.SDK_INT >= 24) {
            bar.setProgress(value, true)
        } else {
            bar.progress = value
        }
    }

    private fun clearProgressRefs() {
        progressLabel = null
        progressBar = null
    }

    private fun renderError(message: String) {
        val root = getLinearLayout()
        root.removeAllViews()
        clearProgressRefs()
        root.addView(textView("Call stats", 18f, bold = true, color = primary))
        addSubtitle(root)
        root.addView(
            textView("Error", 13f, color = muted).apply {
                setPadding(0, dp(14), 0, dp(4))
            },
        )
        root.addView(
            textView(message, 14f, color = primary).apply {
                setPadding(0, 0, 0, dp(16))
            },
        )
        root.addView(rescanButton())
    }

    private fun renderResult(data: CallStatsData?, fetched: Int, fromCache: Int) {
        val root = getLinearLayout()
        root.removeAllViews()
        clearProgressRefs()
        lastData = data
        root.addView(textView("Call stats", 18f, bold = true, color = primary))
        addSubtitle(root)

        if (data == null) {
            root.addView(
                textView("No calls found in this DM.", 14f, color = primary).apply {
                    setPadding(0, dp(16), 0, dp(8))
                },
            )
            root.addView(footer(fetched, null))
            return
        }

        root.addView(hero(data))
        data.ongoingMs?.let { ms ->
            val start = data.ongoingStart ?: ""
            val value =
                if (start.isBlank()) CallStatsFormat.duration(ms) else "${CallStatsFormat.duration(ms)} · started $start"
            addRow(root, "Ongoing call", value)
        }
        addRow(root, "Average per day", CallStatsFormat.duration(data.avgPerDayMs))
        addRow(root, "Average call", CallStatsFormat.duration(data.avgCallMs))
        if (data.isGroup) {
            addRow(root, "Average people in call", String.format(Locale.US, "%.1f", data.avgPeople))
        }
        addRow(root, "Longest call", "${CallStatsFormat.duration(data.longestMs)} · ${data.longestDate}")
        addRow(root, "First call", data.firstDate)

        val chartLabel = textView(
            if (data.monthly) "Time per month" else "Time per day",
            12f,
            color = muted,
        ).apply {
            setPadding(0, dp(16), 0, dp(4))
        }
        root.addView(chartLabel)

        val chart = CallChartView(context)
        chart.bins = data.bins.map { CallChartView.Bin(it.key, it.short, it.ms) }
        chart.onSelect = { bin ->
            chartLabel.text = "${bin.short} · ${CallStatsFormat.duration(bin.ms)}"
        }
        root.addView(
            chart,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)),
        )

        root.addView(footer(fetched, data))
    }

    private fun hero(data: CallStatsData): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, dp(6))
        }
        val first = heroBox(CallStatsFormat.duration(data.totalMs), "Total time")
        val second = heroBox(data.callCount.toString(), "Calls")
        row.addView(
            first,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            },
        )
        row.addView(
            second,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(5)
            },
        )
        return row
    }

    private fun heroBox(big: String, label: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(12), dp(6), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.argb(22, 128, 128, 128))
            }
            addView(
                textView(big, 24f, bold = true, color = primary).apply {
                    gravity = Gravity.CENTER
                },
            )
            addView(
                textView(label, 12f, color = muted).apply {
                    gravity = Gravity.CENTER
                },
            )
        }
    }

    private fun addRow(root: LinearLayout, label: String, value: String) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(9), 0, dp(9))
        }
        row.addView(
            textView(label, 14f, color = muted),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        row.addView(
            textView(value, 14f, bold = true, color = primary).apply {
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        root.addView(row)
        root.addView(
            View(context).apply { setBackgroundColor(dividerColor) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)),
        )
    }

    private fun footer(fetched: Int, data: CallStatsData?): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18), 0, dp(6))
        }
        val info = textView(
            if (fetched > 0) "$fetched new messages scanned" else "nothing new to scan",
            11f,
            color = muted,
        ).apply {
            maxLines = 2
        }
        row.addView(
            info,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (data != null) {
            row.addView(shareButton(data))
            val spacer = View(context)
            row.addView(spacer, LinearLayout.LayoutParams(dp(8), 1))
        }
        row.addView(rescanButton())
        return row
    }

    private fun rescanButton(): MaterialButton {
        return MaterialButton(context).apply {
            text = "Rescan"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(brand)
            cornerRadius = dp(4)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener {
                isEnabled = false
                onRescan?.invoke()
            }
        }
    }

    private fun shareButton(data: CallStatsData): MaterialButton {
        return MaterialButton(context).apply {
            text = "Share"
            textSize = 12f
            isAllCaps = false
            setTextColor(primary)
            setBackgroundColor(Color.parseColor("#4E5058"))
            cornerRadius = dp(4)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener {
                isEnabled = false
                try {
                    shareAsImage(data)
                } catch (t: Throwable) {
                    isEnabled = true
                    Utils.showToast("Failed to share: ${t.message}")
                }
            }
        }
    }

    private fun shareAsImage(data: CallStatsData) {
        val bitmap = renderShareBitmap(data)
        val dir = File(Utils.appContext.cacheDir, "callstats")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "callstats_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }

        val uri = getShareUri(file)
        if (uri == null) {
            Utils.showToast("Could not create a shareable image URI")
            return
        }
        val clipboard = Utils.appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newUri(Utils.appContext.contentResolver, "Call stats", uri)
        clipboard.setPrimaryClip(clip)
        Utils.showToast("Call stats image copied to clipboard")
        dismiss()
    }

    private fun getShareUri(file: File): Uri? {
        val ctx = Utils.appContext
        try {
            val providers = ctx.packageManager.getPackageInfo(
                ctx.packageName,
                android.content.pm.PackageManager.GET_PROVIDERS
            ).providers
            if (providers != null) {
                for (info in providers) {
                    try {
                        val uri = FileProvider.getUriForFile(ctx, info.authority, file)
                        ctx.grantUriPermission(
                            ctx.packageName,
                            uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                        return uri
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }

        val authorities = listOf(
            ctx.packageName + ".file-provider",
            ctx.packageName + ".fileprovider",
            ctx.packageName + ".provider",
            ctx.packageName + ".FileProvider",
        )
        for (authority in authorities) {
            try {
                val uri = FileProvider.getUriForFile(ctx, authority, file)
                ctx.grantUriPermission(ctx.packageName, uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                return uri
            } catch (_: Throwable) {
            }
        }

        return getMediaStoreUri(file)
    }

    private fun getMediaStoreUri(file: File): Uri? {
        val ctx = Utils.appContext
        return try {
            val resolver = ctx.contentResolver
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CallStats")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                @Suppress("DEPRECATION")
                val url = MediaStore.Images.Media.insertImage(resolver, file.absolutePath, file.name, "Call stats")
                if (url != null) Uri.parse(url) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun renderShareBitmap(data: CallStatsData): Bitmap {
        val widthPx = dp(360)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#313338"))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#2B2D31"))
            }
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        card.addView(
            inner,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        inner.addView(textView("Call stats", 24f, bold = true, color = primary))
        if (name.isNotBlank()) {
            inner.addView(
                textView(name, 14f, color = muted).apply {
                    setPadding(0, dp(4), 0, 0)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
        }

        val heroRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(18), 0, 0)
        }
        heroRow.addView(
            shareHeroBox(CallStatsFormat.duration(data.totalMs), "TOTAL TIME", true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
        )
        heroRow.addView(
            shareHeroBox(data.callCount.toString(), "CALLS", false),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        inner.addView(heroRow)

        val statRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        statRow.addView(
            shareStatTile("Avg / day", CallStatsFormat.duration(data.avgPerDayMs)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
        )
        statRow.addView(
            shareStatTile("Avg call", CallStatsFormat.duration(data.avgCallMs)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
        )
        statRow.addView(
            shareStatTile("Longest", CallStatsFormat.duration(data.longestMs)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        inner.addView(statRow)

        inner.addView(
            textView(if (data.monthly) "TIME PER MONTH" else "TIME PER DAY", 11f, bold = true, color = muted).apply {
                setPadding(0, dp(20), 0, dp(8))
                letterSpacing = 0.05f
            }
        )

        val chartCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1E1F22"))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val chart = CallChartView(context)
        chart.bins = data.bins.map { CallChartView.Bin(it.key, it.short, it.ms) }
        chartCard.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)))
        inner.addView(chartCard)

        addShareRow(inner, "First call", data.firstDate)
        data.ongoingMs?.let { ms ->
            val start = data.ongoingStart ?: ""
            val value =
                if (start.isBlank()) CallStatsFormat.duration(ms) else "${CallStatsFormat.duration(ms)} · started $start"
            addShareRow(inner, "Ongoing call", value, valueColor = Color.parseColor("#D7F5E3"))
        }

        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        card.measure(widthSpec, heightSpec)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)

        val bitmap = Bitmap.createBitmap(card.measuredWidth, card.measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        card.draw(canvas)
        return bitmap
    }

    private fun shareHeroBox(value: String, label: String, accent: Boolean): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1E1F22"))
            }
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(textView(label, 11f, color = muted).apply { letterSpacing = 0.05f })
            addView(
                textView(value, 28f, bold = true, color = if (accent) primary else primary).apply {
                    setPadding(0, dp(6), 0, 0)
                }
            )
        }
    }

    private fun shareStatTile(label: String, value: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#232428"))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(textView(label, 12f, color = muted))
            addView(
                textView(value, 14f, bold = true, color = primary).apply {
                    setPadding(0, dp(6), 0, 0)
                }
            )
        }
    }

    private fun addShareRow(root: LinearLayout, label: String, value: String, valueColor: Int = primary) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        row.addView(
            textView(label, 13f, color = muted),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(
            textView(value, 13f, bold = true, color = valueColor).apply {
                gravity = Gravity.END
            }
        )
        root.addView(row)
        root.addView(
            View(context).apply { setBackgroundColor(dividerColor) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(10) }
        )
    }

    private fun addSubtitle(root: LinearLayout) {
        if (name.isBlank()) return
        root.addView(
            textView(name, 13f, color = muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            },
        )
    }

    private fun textView(
        text: String,
        size: Float,
        bold: Boolean = false,
        color: Int = primary,
    ): TextView {
        return TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setTextColor(color)
        }
    }


    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
}
