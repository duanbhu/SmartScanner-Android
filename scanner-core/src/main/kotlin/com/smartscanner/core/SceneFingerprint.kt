package com.smartscanner.core
class SceneFingerprint(private val values:DoubleArray){
 fun differsFrom(old:SceneFingerprint?):Boolean {if(old==null||old.values.size!=values.size||values.isEmpty())return false;return values.indices.sumOf{kotlin.math.abs(values[it]-old.values[it])}/values.size>.20}
}
