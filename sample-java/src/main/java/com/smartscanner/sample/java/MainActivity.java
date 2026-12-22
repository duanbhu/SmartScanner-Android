package com.smartscanner.sample.java;
import android.Manifest;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.content.pm.PackageManager;
import androidx.activity.ComponentActivity;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;
import com.smartscanner.camera.*;
import com.smartscanner.core.*;
import com.smartscanner.ui.ScannerView;
public class MainActivity extends ComponentActivity {
 private ScannerView scanner;
 private ScannerViewModel model;
 @Override public void onCreate(Bundle state) {
  super.onCreate(state);model=new ViewModelProvider(this).get(ScannerViewModel.class);
  ScanConfiguration config = ScanScenario.PHONE_OR_VIRTUAL.configuration(OcrEngine.PPOCR, null);
  config.setSupportsLineBreaks(true);
  if (!model.getSession().isConfigured()) model.getSession().configure(config);
  scanner = new ScannerView(this);
  // 与 MobileExt 群呼一致，边框和 OCR 共用按预览宽度缩放的区域。
  scanner.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
   int width = r - l, height = b - t;
   if (width <= 0 || height <= 0 || (width == oldR - oldL && height == oldB - oldT)) return;
   float boxHeight = Math.min(1f, width * (82f / 375f) / height);
   float top = Math.min(.32f, 1f - boxHeight);
   scanner.setScanRegion(new RectF(22f / 375f, top, 353f / 375f, top + boxHeight));
  });
  FrameLayout root = new FrameLayout(this);
  root.addView(scanner, new FrameLayout.LayoutParams(-1, -1));
  TextView label = new TextView(this);
  label.setText("请对准手机号或虚拟号");
  label.setTextColor(0xffffffff);
  label.setBackgroundColor(0xaa000000);
  label.setGravity(Gravity.CENTER);
  label.setTextSize(20);
  int padding = Math.round(16 * getResources().getDisplayMetrics().density);
  label.setPadding(padding, padding, padding, padding);
  FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
  layout.bottomMargin = padding * 4;
  root.addView(label, layout);
  setContentView(root);
  Vibrator vibrator = Build.VERSION.SDK_INT >= 31
      ? getSystemService(VibratorManager.class).getDefaultVibrator()
      : getSystemService(Vibrator.class);
  model.getSession().setResultListener(result -> {
   String number = result.getVirtualNumber() != null ? result.getVirtualNumber() : result.getPhone();
   if (number == null || number.isEmpty()) return;
   label.setText(number);
   if (vibrator != null) vibrator.vibrate(VibrationEffect.createOneShot(65, VibrationEffect.DEFAULT_AMPLITUDE));
   android.util.Log.i("SmartScannerJava","event="+result.getEventID()+" hits="+result.getConfirmationCount());
  });
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.getSession());else requestPermissions(new String[]{Manifest.permission.CAMERA},10);
 }
 @Override public void onRequestPermissionsResult(int request,String[] p,int[] r){super.onRequestPermissionsResult(request,p,r);if(request==10&&r.length>0&&r[0]==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.getSession());}
 @Override public void onDestroy(){scanner.unbind();model.getSession().setResultListener(null);super.onDestroy();}
}
