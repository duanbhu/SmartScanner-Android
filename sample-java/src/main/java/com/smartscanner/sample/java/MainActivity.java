package com.smartscanner.sample.java;
import android.Manifest;
import android.os.Bundle;
import android.content.pm.PackageManager;
import androidx.activity.ComponentActivity;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;
import com.smartscanner.camera.*;
import com.smartscanner.core.ScanConfiguration;
import com.smartscanner.ui.ScannerView;
public class MainActivity extends ComponentActivity {
 private ScannerView scanner;
 private ScannerViewModel model;
 @Override public void onCreate(Bundle state) {
  super.onCreate(state);model=new ViewModelProvider(this).get(ScannerViewModel.class);
  ScanConfiguration config=new ScanConfiguration();config.setSupportsLineBreaks(true);
  String engine=getIntent().getStringExtra("recognitionEngine");
  String codes=getIntent().getStringExtra("barcodeEngine");
  if(!model.getSession().isConfigured())model.getSession().configure(config,engine==null?ScannerEngine.ONNX:ScannerEngine.valueOf(engine),codes==null?BarcodeEngine.ZXING:BarcodeEngine.valueOf(codes));
  scanner=new ScannerView(this);setContentView(scanner);
  model.getSession().setResultListener(result -> android.util.Log.i("SmartScannerJava","event="+result.getEventID()+" hits="+result.getConfirmationCount()));
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.getSession());else requestPermissions(new String[]{Manifest.permission.CAMERA},10);
 }
 @Override public void onRequestPermissionsResult(int request,String[] p,int[] r){super.onRequestPermissionsResult(request,p,r);if(request==10&&r.length>0&&r[0]==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.getSession());}
 @Override public void onDestroy(){scanner.unbind();model.getSession().setResultListener(null);super.onDestroy();}
}
