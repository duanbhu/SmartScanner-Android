package com.smartscanner.sample.kotlin
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.RectF
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import androidx.core.view.updateLayoutParams
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.os.Bundle
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.smartscanner.camera.*
import com.smartscanner.core.*
import com.smartscanner.ui.ScannerView
class MainActivity:ComponentActivity(){
 private val model by lazy{ViewModelProvider(this)[ScannerViewModel::class.java]}
 private lateinit var scanner:ScannerView
 private lateinit var label:TextView
 private var lastResult=""
 private var currentStatus="scanning"
 private var scanPrompt = "请对准条码或二维码"
 private lateinit var pairPanel: LinearLayout
 private lateinit var pairStatus: TextView
 private lateinit var guide: FrameLayout
 private lateinit var scanLine: View
 private lateinit var orderValue: TextView
 private lateinit var phoneValue: TextView
 private var paired = false
 private var region: RectF? = null
 private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

 private fun setupPairLayout(root: FrameLayout) {
  fun caption(size: Float) = TextView(this).apply {
   textSize = size
   gravity = Gravity.CENTER
   setTextColor(Color.WHITE)
   setShadowLayer(dp(3).toFloat(), 0f, 1f, Color.BLACK)
  }
  fun cornerFrame(color: Int) = FrameLayout(this).apply {
   for (side in listOf(Gravity.START, Gravity.END)) {
    for (edge in listOf(Gravity.TOP, Gravity.BOTTOM)) {
     addView(View(context).apply { setBackgroundColor(color) }, FrameLayout.LayoutParams(dp(22),dp(3),side or edge))
     addView(View(context).apply { setBackgroundColor(color) }, FrameLayout.LayoutParams(dp(3),dp(22),side or edge))
    }
   }
  }
  guide = cornerFrame(Color.WHITE)
  // iOS insideAreaView is inset 40 from the preview. The outer guide already accounts for 16.
  val outerInset = dp(16)
  val innerInset = dp(40) - outerInset
  guide.addView(cornerFrame(Color.RED), FrameLayout.LayoutParams(-1, dp(82), Gravity.CENTER).apply {
   setMargins(innerInset, 0, innerInset, 0)
  })
  scanLine = View(this).apply { setBackgroundColor(Color.RED) }
  guide.addView(scanLine, FrameLayout.LayoutParams(1, dp(1), Gravity.CENTER))
  guide.addView(caption(14f).apply { text = "请将手机号靠近红线" },
      FrameLayout.LayoutParams(-1, dp(30), Gravity.CENTER).apply { bottomMargin = dp(25) })
  root.addView(guide, FrameLayout.LayoutParams(-1,-1).apply {
   setMargins(outerInset, dp(69), outerInset, dp(208))
  })
  pairStatus = caption(15f)
  root.addView(pairStatus, FrameLayout.LayoutParams(-1, dp(44), Gravity.BOTTOM).apply {
   leftMargin = dp(24)
   rightMargin = dp(24)
  })
  pairPanel = LinearLayout(this).apply {
   orientation = LinearLayout.VERTICAL
   background = GradientDrawable().apply {
    setColor(Color.WHITE)
    val r = dp(16).toFloat()
    cornerRadii = floatArrayOf(r,r,r,r,0f,0f,0f,0f)
   }
   setPadding(dp(20),dp(8),dp(20),dp(12))
  }
  fun row(title: String): TextView {
   val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(54) }
   row.addView(TextView(this).apply {
    text = title
    textSize = 16f
    setTextColor(0xff262626.toInt())
   }, LinearLayout.LayoutParams(dp(72), -2))
   val field = TextView(this).apply { textSize = 18f; setTextColor(Color.BLACK); setHintTextColor(0xff6e6e6e.toInt()) }
   row.addView(field, LinearLayout.LayoutParams(0,-2,1f))
   pairPanel.addView(row, LinearLayout.LayoutParams(-1,-2))
   return field
  }
  orderValue = row("运单号").apply { hint = "等待扫描运单号" }
  pairPanel.addView(View(this).apply { setBackgroundColor(0xffe6e6e6.toInt()) }, LinearLayout.LayoutParams(-1,1))
  phoneValue = row("手机号").apply { hint = "等待扫描联系号码" }
  val next = Button(this).apply {
   text = "继续扫"
   setTextColor(Color.WHITE)
   textSize = 17f
   background = RippleDrawable(ColorStateList.valueOf(0x33000000), GradientDrawable().apply {
    cornerRadius = dp(8).toFloat()
    setColor(0xff5c7dff.toInt())
   }, null)
   setOnClickListener {
    clearPair()
    currentStatus = "scanning"
    model.session.rescanCurrentTarget()
    renderStatus()
   }
  }
  pairPanel.addView(next, LinearLayout.LayoutParams(-1,dp(48)).apply { topMargin = dp(12) })
  root.addView(pairPanel, FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
  pairPanel.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
   if (paired) {
    val bottom = pairPanel.height + dp(20)
    if ((guide.layoutParams as FrameLayout.LayoutParams).bottomMargin != bottom)
     guide.updateLayoutParams<FrameLayout.LayoutParams> { bottomMargin = bottom }
    pairStatus.updateLayoutParams<FrameLayout.LayoutParams> { bottomMargin = bottom + dp(6) }
   }
  }
  guide.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> updatePairRegion() }
  listOf(pairPanel, guide, pairStatus).forEach { it.visibility = View.GONE }
 }

 // MobileExt 群呼按 375 宽设计稿缩放，边框和 OCR 共用同一个区域。
 private fun updatePhoneRegion() {
  if (diagnosticScene != ScanScenario.PHONE_OR_VIRTUAL || scanner.width <= 0 || scanner.height <= 0) return
  val height = (scanner.width * (82f / 375f) / scanner.height).coerceAtMost(1f)
  val top = minOf(.32f, 1f - height)
  val next = RectF(22f / 375f, top, 353f / 375f, top + height)
  if (next != region) {
   scanner.setScanRegion(next)
   region = next
  }
 }

 // Same geometry as CameraScanView.nearLine. Only OCR receives this crop.
 private fun updatePairRegion() {
  if (!paired || scanner.width == 0 || scanner.height == 0 || guide.width == 0 || guide.height == 0) return
  val lineWidth = (guide.width * .8f).toInt()
  if (scanLine.layoutParams.width != lineWidth) scanLine.updateLayoutParams { width = lineWidth }
  val x = guide.left - scanner.left + (guide.width - lineWidth) / 2f
  val y = guide.top - scanner.top + guide.height / 2f
  val w = scanner.width.toFloat()
  val h = scanner.height.toFloat()
  val next = RectF(x/w, (y-dp(60)).coerceAtLeast(0f)/h, (x+lineWidth)/w, (y+dp(50)).coerceAtMost(h)/h)
  if (next != region && next.height() > 0 && orderValue.text.isEmpty()) {
   scanner.setScanRegion(next)
   region = next
  }
 }

 private fun clearPair() {
  orderValue.text = ""
  phoneValue.text = ""
  guide.visibility = if (paired) View.VISIBLE else View.GONE
  scanLine.clearAnimation()
  if (paired) {
   updatePairRegion()
   scanLine.startAnimation(AlphaAnimation(1f, 0f).apply {
    duration = 500
    repeatMode = Animation.REVERSE
    repeatCount = Animation.INFINITE
   })
  }
 }
 private fun renderStatus(){
  if (paired) {
   pairStatus.text = when {
    orderValue.text.isNotEmpty() -> "已识别"
    currentStatus == "scanning" || currentStatus == "waitingForOrderNumber" -> "请将面单条码留在画面内"
    currentStatus == "multipleTargets" -> "请将一张目标面单放入画面"
    currentStatus == "waitingForContactNumber" || currentStatus == "fieldIncomplete" -> "等待联系号码"
    currentStatus == "thermalPaused" -> "设备温度较高，扫描已暂停"
    currentStatus == "paused" -> "扫描已暂停"
    else -> currentStatus
   }
   return
  }
  val status = when (currentStatus) {
   "scanning" -> scanPrompt
   "waitingForOrderNumber" -> "请将面单条码留在画面内"
   "waitingForContactNumber", "fieldIncomplete" -> "请将完整联系号码放入框内"
   "multipleTargets" -> "请将一张目标面单放入画面"
   else -> currentStatus
  }
  label.text=if(lastResult.isEmpty())status else "$lastResult\n$status"
 }
 @Suppress("DEPRECATION")
 private val resultVibrator: Vibrator? by lazy {
  if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
  else getSystemService(Vibrator::class.java)
 }
 private var count=0
 private var frames=0
 private var lastMetricsLog=0L
 private var pairRows = 0
 private var diagnosticScene = ScanScenario.CODE
 private fun logPair(info: Map<String, Any>) {
  val row = info + mapOf("uptimeMs" to android.os.SystemClock.elapsedRealtime(), "scenario" to diagnosticScene.name)
  diagnosticWriter.execute {
   try {
    val file = java.io.File(cacheDir, "pair-detail-${pairRows / 150 % 2}.jsonl")
    val line = org.json.JSONObject(row).toString() + "\n"
    if (pairRows % 150 == 0) file.writeText(line) else file.appendText(line)
    pairRows++
   } catch (_: java.io.IOException) { pairRows = 0 }
  }
 }
 private val diagnosticWriter=java.util.concurrent.Executors.newSingleThreadExecutor()
 private val diagnosticRows=ArrayDeque<String>() // writer-owned; bounded, numeric values only
 private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){if(it)scanner.bind(this,model.session)else {currentStatus="请允许使用相机";renderStatus()}}
 override fun onCreate(state:Bundle?){super.onCreate(state);scanner=ScannerView(this).apply{setScanRegion(RectF(0f,0f,1f,1f))};val root=FrameLayout(this);root.addView(scanner);label=TextView(this).apply{setTextColor(-1);setBackgroundColor(0xaa000000.toInt());text=scanPrompt;textSize=20f};root.addView(label,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));val reset=Button(this).apply{text="重新识别当前目标";setOnClickListener{lastResult="";currentStatus="scanning";renderStatus();model.session.rescanCurrentTarget()}};root.addView(reset,FrameLayout.LayoutParams(-2,140,Gravity.TOP or Gravity.END))
  scanner.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePhoneRegion() }
  setupPairLayout(root)
  ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
   val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
   view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
   insets
  }
  setContentView(root)
  val scenes = ScanScenario.entries
  fun configure(scene: ScanScenario) {
   val c = scene.configuration(
       ocr = OcrEngine.PPOCR.takeIf { scene.kinds.any { !it.isCode } },
       barcode = BarcodeEngine.MLKIT.takeIf { scene.kinds.any { it.isCode } },
       allowVirtual = scene == ScanScenario.ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL
   ).apply {
    if (pairsOrderAndNumber) {
     mode = ScanMode.singleShot
     parallelRecognition = true
    }
    supportsLineBreaks = true
    detectMultipleCodes = requiresOrderNumber
   }
   diagnosticScene = scene
   paired = c.pairsOrderAndNumber
   region = null
   pairPanel.visibility = if (paired) View.VISIBLE else View.GONE
   pairStatus.visibility = pairPanel.visibility
   label.visibility = if (paired) View.GONE else View.VISIBLE
   reset.visibility = label.visibility
   clearPair()
   if (c.kinds.all { it.isCode }) scanner.setScanRegion(RectF(0f, 0f, 1f, 1f))
   else if (scene == ScanScenario.PHONE_OR_VIRTUAL) updatePhoneRegion()
   else if (!paired) scanner.useDefaultScanRegion()
   else if (region == null) scanner.useDefaultScanRegion(verticalOffsetDp = 52f)
   scanner.shadesOutsideScanRegion = !paired
   scanner.showsScanRegionBorder = !paired
   scanPrompt = when (scene) {
    ScanScenario.ORDER_NUMBER -> "请对准面单条码"
    ScanScenario.ORDER_AND_CONTACT, ScanScenario.ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL ->
     "请将手机号靠近红线"
    ScanScenario.CONTACT -> "请对准手机号或隐私号"
    ScanScenario.PHONE_OR_VIRTUAL -> "请对准手机号或虚拟号"
    ScanScenario.CODE -> "请对准条码或二维码"
   }
   lastResult = ""
   model.session.configure(c)
   currentStatus = model.session.lastError?.message ?: "scanning"
   renderStatus()
  }
  val picker = Spinner(this)
  picker.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(
      "仅单号", "单号＋手机或隐私号", "单号＋手机、隐私或虚拟号", "手机或隐私号", "手机或虚拟号", "条码或二维码"
  ))
  picker.setSelection(ScanScenario.CODE.ordinal)
  picker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
   override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
   override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
    configure(scenes[position])
   }
  }
  root.addView(picker, FrameLayout.LayoutParams(-2,dp(48),Gravity.TOP or Gravity.START))
  if (!model.session.isConfigured) configure(ScanScenario.CODE)
  model.session.resultListener = ScanResultListener {
   val order = it.orderNumber ?: it.barcode ?: it.qrcode
   val phone = it.virtualNumber ?: it.phone ?: it.privacyNumber
   if (paired) {
    if (orderValue.text.isNotEmpty() || order.isNullOrEmpty() || phone.isNullOrEmpty()) return@ScanResultListener
    orderValue.text = order
    phoneValue.text = phone
    scanLine.clearAnimation()
    guide.visibility = View.INVISIBLE
   } else {
    val values = listOfNotNull(order, phone).filter { value -> value.isNotEmpty() }
    if (values.isEmpty()) return@ScanResultListener
    count++
    lastResult = "已识别 $count 次\n${values.joinToString(" · ")}\n${it.confirmationMethod} · ${it.confirmationCount} 帧"
   }
   renderStatus()
   resultVibrator?.vibrate(VibrationEffect.createOneShot(65, VibrationEffect.DEFAULT_AMPLITUDE))
  }
  model.session.statusListener=ScanStatusListener{currentStatus=it;renderStatus()}
  model.session.lastError?.let{currentStatus=it.message?:"engineUnavailable";renderStatus()}
  model.session.diagnosticListener=ScanDiagnosticListener{_,latency,_,candidates,_->frames++;if(frames%50==0)android.util.Log.i("SmartScanner","frames=$frames latencyMs=$latency candidates=$candidates")}
  model.session.pairDiagnosticListener = ::logPair
  model.session.performanceListener = { metrics ->
   val now = android.os.SystemClock.elapsedRealtime()
   val flush = now - lastMetricsLog >= 1000 || metrics["eventCreated"] == 1.0 || metrics["callbackDelivered"] == 1.0
   if (flush) lastMetricsLog = now
   if (paired || flush) diagnosticWriter.execute {
    val row = "elapsedMs=$now " + metrics.entries.joinToString(" ") { (key, value) ->
     "$key=${"%.1f".format(java.util.Locale.US, value)}"
    }
    diagnosticRows.addLast(row)
    while (diagnosticRows.size > 300) diagnosticRows.removeFirst()
    if (flush) {
     android.util.Log.i("SmartScannerBarcode", row)
     try {
      java.io.File(cacheDir, "barcode-performance.log").writeText(diagnosticRows.joinToString("\n"))
     } catch (_: java.io.IOException) {}
    }
   }
  }
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.session)else permission.launch(Manifest.permission.CAMERA)
 }
 override fun onDestroy(){scanner.unbind();model.session.resultListener=null;model.session.statusListener=null;model.session.diagnosticListener=null;model.session.performanceListener=null;model.session.pairDiagnosticListener=null;diagnosticWriter.shutdown();super.onDestroy()}
}
